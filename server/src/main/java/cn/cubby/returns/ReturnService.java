package cn.cubby.returns;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** I01 拒收申请与撤回、I02 线下交接后登记退回。 */
@Service
public class ReturnService {
    /** staff 为工作人员会话，id 为工作人员或收件账户编号。 */
    public record Actor(boolean staff, String id) {}

    /** 申请回执及是否首次登记（首次 201，重复 200）。 */
    public record RefusalOutcome(RefusalReceipt receipt, boolean first) {}

    private static final String SELECT = """
            SELECT p.parcel_id,p.carrier_name,p.waybill_no,p.pickup_code,p.parcel_status,p.shelf_no,p.layer_no,
                   p.shelved_time IS NOT NULL AS shelved,p.is_occupying,p.exception_status,p.recipient_id,
                   p.recipient_mobile,p.inbound_time,p.expire_time,p.return_reason,p.return_time,
                   EXISTS (SELECT 1 FROM pickup_record x WHERE x.parcel_id=p.parcel_id) AS picked,
                   EXISTS (SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS refused,
                   (SELECT r.request_id FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS request_id,
                   (SELECT r.requested_time FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS requested_time,
                   (SELECT r.request_source FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS request_source
            FROM parcel p WHERE p.parcel_id=?
            """;

    private record Parcel(String id, String carrier, String waybill, String code, int status, String shelf, int layer,
                          boolean shelved, boolean occupying, Integer exceptionStatus, String recipientId,
                          String recipientMobile, LocalDateTime inboundTime, LocalDateTime expireTime,
                          Integer returnReason, LocalDateTime returnTime, boolean picked, boolean refused,
                          Long requestId, LocalDateTime requestedTime, Integer requestSource) {}

    private final JdbcTemplate db;
    private final Clock clock;
    private final TransactionTemplate tx;

    public ReturnService(JdbcTemplate db, Clock clock, TransactionTemplate tx) {
        this.db = db;
        this.clock = clock;
        this.tx = tx;
    }

    // ------------------------------------------------------------ I01 拒收申请

    public RefusalOutcome refuse(String parcelId, RefusalInput input, Actor actor) {
        if (input == null || !Boolean.TRUE.equals(input.getConfirmed())) throw invalidConsent();
        String callback = normalize(input.getCallbackMobile());
        if (actor.staff() && callback.isEmpty()) throw invalidConsent();
        try {
            return tx.execute(status -> {
                Parcel p = lockParcel(parcelId);
                visible(p, actor);
                if (p.status() == 3) throw new BusinessException(409, ALREADY_RETURNED, "该包裹已退回，无法拒收！");
                if (p.status() == 2 || p.picked())
                    throw new BusinessException(409, ALREADY_PICKED_UP, "该包裹已出库，无法拒收！");
                if (actor.staff()) verifyCallback(p, callback);
                else if (!p.shelved())
                    throw new BusinessException(403, STAFF_ASSISTANCE_REQUIRED, "包裹尚未上架，请联系工作人员代办！");
                if (p.requestId() != null) return new RefusalOutcome(receipt(p), false);
                LocalDateTime now = now();
                int source = actor.staff() ? 1 : 0;
                long requestId = db.queryForObject("""
                        INSERT INTO refusal_request(parcel_id,requested_time,request_source,oper_id)
                        VALUES (?,?,?,?) RETURNING request_id
                        """, Long.class, p.id(), now, source, source == 1 ? actor.id() : null);
                var receipt = new RefusalReceipt(p.id(), offset(now), RefusalReceipt.SourceEnum.fromValue(source),
                        receiptStatus(p), requestId);
                return new RefusalOutcome(receipt, true);
            });
        } catch (DuplicateKeyException conflict) {
            return tx.execute(status -> {
                Parcel p = lockParcel(parcelId);
                if (p == null || p.requestId() == null)
                    throw new BusinessException(500, RETURN_FAILED, "提交失败，请重试！");
                return new RefusalOutcome(receipt(p), false);
            });
        } catch (DataAccessException | TransactionException ex) {
            throw failed();
        }
    }

    private static BusinessException invalidConsent() {
        return new BusinessException(400, INVALID_CONSENT, "请先核实收件人身份和本次办理意愿！");
    }

    private static BusinessException notFound() {
        return new BusinessException(404, RETURN_NOT_FOUND, "未找到可办理的包裹，请核对包裹编号！");
    }

    private static BusinessException failed() {
        return new BusinessException(500, RETURN_FAILED, "提交失败，请重试！");
    }

    private static BusinessException invalidWithdrawal() {
        return new BusinessException(409, INVALID_WITHDRAWAL, "无法撤回，请刷新包裹详情核对！");
    }

    private static void visible(Parcel p, Actor actor) {
        if (p == null || !actor.staff() && !actor.id().equals(p.recipientId())) throw notFound();
    }

    private static String normalize(String input) {
        return input == null ? "" : input.strip().replaceFirst("^\\+86", "");
    }

    /** 回拨号码核对收件账户当前已验证号码，未绑定时核对面单登记号码。 */
    private void verifyCallback(Parcel p, String callback) {
        String expected = p.recipientId() != null
                ? db.queryForObject("SELECT mobile FROM user_account WHERE user_id=?", String.class, p.recipientId())
                : p.recipientMobile();
        if (expected == null || !expected.equals(callback)) throw invalidConsent();
    }

    private static RefusalReceipt.StatusEnum receiptStatus(Parcel p) {
        return p.exceptionStatus() != null && p.exceptionStatus() <= 1
                ? RefusalReceipt.StatusEnum.INVESTIGATING : RefusalReceipt.StatusEnum.PENDING;
    }

    private RefusalReceipt receipt(Parcel p) {
        return new RefusalReceipt(p.id(), offset(p.requestedTime()),
                RefusalReceipt.SourceEnum.fromValue(p.requestSource()), receiptStatus(p), p.requestId());
    }

    // ------------------------------------------------------------ I01 撤回

    public WithdrawalReceipt withdraw(String parcelId, WithdrawalInput input, Actor actor) {
        if (input == null || !Boolean.TRUE.equals(input.getConfirmed())) throw invalidConsent();
        if (input.getRequestId() == null) throw new BusinessException(400, INVALID_WITHDRAWAL, "无法撤回，请刷新包裹详情核对！");
        String callback = normalize(input.getCallbackMobile());
        if (actor.staff() && callback.isEmpty()) throw invalidConsent();
        try {
            return tx.execute(status -> {
                Parcel p = lockParcel(parcelId);
                visible(p, actor);
                if (p.status() != 0 || p.picked()) throw invalidWithdrawal();
                if (actor.staff()) verifyCallback(p, callback);
                else if (!p.shelved())
                    throw new BusinessException(403, STAFF_ASSISTANCE_REQUIRED, "包裹尚未上架，请联系工作人员代办！");
                if (p.requestId() == null || !p.requestId().equals(input.getRequestId())) throw invalidWithdrawal();
                LocalDateTime now = now();
                int updated = db.update("""
                        UPDATE refusal_request SET withdrawn_time=?,withdraw_oper_id=?
                        WHERE request_id=? AND parcel_id=? AND withdrawn_time IS NULL
                        """, now, actor.staff() ? actor.id() : null, input.getRequestId(), p.id());
                if (updated != 1) throw invalidWithdrawal();
                var receipt = new WithdrawalReceipt(input.getRequestId(), p.id(), offset(now), location(p),
                        WithdrawalReceipt.StatusEnum.fromValue(withdrawStatus(p, now)));
                if (p.shelved()) receipt.pickupCode(p.code());
                return receipt;
            });
        } catch (DataAccessException | TransactionException ex) {
            throw failed();
        }
    }

    private static BusinessException mismatch() {
        return new BusinessException(409, COUNT_MISMATCH, "库位件数不符，请在盘点页按占用记录重算本层存量！");
    }

    private static String location(Parcel p) {
        if (!p.shelved()) return "待上架";
        return p.occupying() ? p.shelf() + " 号货架第 " + p.layer() + " 层" : "超期区";
    }

    private static String withdrawStatus(Parcel p, LocalDateTime now) {
        if (p.exceptionStatus() != null && p.exceptionStatus() <= 1) return "INVESTIGATING";
        return now.isAfter(p.expireTime()) ? "OVERDUE" : "IN_STOCK";
    }

    // ------------------------------------------------------------ I02 退回登记

    public ReturnReceipt register(String parcelId, ReturnInput input, String operator) {
        if (input == null) throw new BusinessException(400, HANDOVER_REQUIRED, "尚未完成实物交接，请保留待办！");
        String carrier = input.getCarrierName() == null ? null : input.getCarrierName().getValue();
        Integer reason = input.getReason() == null ? null : input.getReason().getValue();
        LocalDateTime time = input.getReturnTime() == null ? null
                : input.getReturnTime().atZoneSameInstant(clock.getZone()).toLocalDateTime()
                        .truncatedTo(ChronoUnit.SECONDS);
        try {
            return tx.execute(status -> applyReturn(parcelId, carrier, reason, input.getHandedOver(), time, false));
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            throw failed();
        }
    }

    /** F02 在结案事务内调用，正在调查的包裹只允许经此办理。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void handover(String parcelId, String operator, int reason, String carrier, LocalDateTime time) {
        try {
            applyReturn(parcelId, carrier, reason, true, time == null ? null : time.truncatedTo(ChronoUnit.SECONDS), true);
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            throw failed();
        }
    }

    private ReturnReceipt applyReturn(String parcelId, String carrier, Integer reason, Boolean handedOver,
                                      LocalDateTime time, boolean flow) {
        Parcel p = lockParcel(parcelId);
        if (p == null) throw notFound();
        if (p.status() == 3) return receipt(p.id(), p.returnReason(), p.returnTime(), true);
        if (p.status() == 2 || p.picked())
            throw new BusinessException(409, RETURN_AFTER_PICKUP, "该包裹已出库，无法登记退回！");
        if (p.status() != 0) throw failed();
        if (!flow && p.exceptionStatus() != null && p.exceptionStatus() <= 1)
            throw new BusinessException(409, UNDER_INVESTIGATION, "包裹正在调查，请先核实去向！");
        if (!Boolean.TRUE.equals(handedOver))
            throw new BusinessException(400, HANDOVER_REQUIRED, "尚未完成实物交接，请保留待办！");
        if (carrier == null || !carrier.equals(p.carrier()))
            throw new BusinessException(400, CARRIER_MISMATCH, "承运商不符，请核对面单和交接单！");
        if (reason == null || reason != 0 && reason != 1)
            throw new BusinessException(400, INVALID_REASON, "请选择超期或拒收！");
        LocalDateTime now = now();
        if (time == null || time.isBefore(p.inboundTime()) || time.isAfter(now))
            throw new BusinessException(400, INVALID_RETURN_TIME, "请核对签收单上的实际交接时间！");
        if (p.refused()) {
            if (reason != 1) throw new BusinessException(409, REASON_MISMATCH, "退件依据不符，请刷新清单核对！");
            if (time.isBefore(p.requestedTime()))
                throw new BusinessException(400, INVALID_RETURN_TIME, "请核对签收单上的实际交接时间！");
        } else {
            if (reason != 0) throw new BusinessException(409, REASON_MISMATCH, "退件依据不符，请刷新清单核对！");
            if (!time.isAfter(p.expireTime()))
                throw new BusinessException(400, INVALID_RETURN_TIME, "请核对签收单上的实际交接时间！");
        }
        boolean occupying = p.occupying();
        if (occupying) verifyLayer(p);
        int updated = db.update("""
                UPDATE parcel SET parcel_status=3,return_reason=?,return_time=?,is_occupying=false
                WHERE parcel_id=? AND parcel_status=0
                """, reason, time, p.id());
        if (updated != 1) throw failed();
        if (occupying) {
            int changed = db.update("""
                    UPDATE shelf_location SET stored_count=stored_count-1
                    WHERE shelf_no=? AND layer_no=? AND stored_count>0
                    """, p.shelf(), p.layer());
            if (changed != 1) throw mismatch();
        }
        return receipt(p.id(), reason, time, false);
    }

    private void verifyLayer(Parcel p) {
        var counts = db.queryForList("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE",
                Integer.class, p.shelf(), p.layer());
        if (counts.isEmpty()) throw failed();
        int counted = db.queryForObject("SELECT count(*) FROM parcel WHERE shelf_no=? AND layer_no=? AND is_occupying",
                Integer.class, p.shelf(), p.layer());
        if (counts.getFirst() <= 0 || counts.getFirst() != counted) throw mismatch();
    }

    private ReturnReceipt receipt(String parcelId, Integer reason, LocalDateTime time, boolean reused) {
        return new ReturnReceipt(parcelId, ReturnReceipt.ReasonEnum.fromValue(reason), offset(time),
                ReturnReceipt.ParcelStatusEnum.NUMBER_3, false, reused);
    }

    // ------------------------------------------------------------ 共用

    private Parcel lockParcel(String parcelId) {
        return db.query(SELECT + " FOR UPDATE OF p", this::map, parcelId).stream().findFirst().orElse(null);
    }

    private Parcel map(ResultSet rs, int n) throws SQLException {
        return new Parcel(rs.getString("parcel_id"), rs.getString("carrier_name"), rs.getString("waybill_no"),
                rs.getString("pickup_code"), rs.getInt("parcel_status"), rs.getString("shelf_no"),
                rs.getInt("layer_no"), rs.getBoolean("shelved"), rs.getBoolean("is_occupying"),
                rs.getObject("exception_status", Integer.class), rs.getString("recipient_id"),
                rs.getString("recipient_mobile"), rs.getObject("inbound_time", LocalDateTime.class),
                rs.getObject("expire_time", LocalDateTime.class), rs.getObject("return_reason", Integer.class),
                rs.getObject("return_time", LocalDateTime.class), rs.getBoolean("picked"), rs.getBoolean("refused"),
                rs.getObject("request_id", Long.class), rs.getObject("requested_time", LocalDateTime.class),
                rs.getObject("request_source", Integer.class));
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
    }

    private OffsetDateTime offset(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }
}
