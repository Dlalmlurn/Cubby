package cn.cubby.retention;

import cn.cubby.api.model.PickupReceipt;
import cn.cubby.api.model.PickupReview;
import cn.cubby.api.model.ReviewResult;
import cn.cubby.common.BusinessException;
import cn.cubby.exception.Investigations;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.common.ErrorCode.*;

/** C02 漏扫核实与工作人员补登：已登记的返回原回执，仍在架不改库存，去向不明转 F01。 */
@Service
class SupplementalPickup {
    private static final Logger log = LoggerFactory.getLogger(SupplementalPickup.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Investigations investigations;
    private final Optional<PickupOutbound> outbound;

    SupplementalPickup(JdbcTemplate db, TransactionTemplate tx, Clock clock, Investigations investigations,
                       Optional<PickupOutbound> outbound) {
        this.db = db;
        this.tx = tx;
        this.clock = clock;
        this.investigations = investigations;
        this.outbound = outbound;
    }

    private record ParcelState(int status, LocalDateTime shelvedTime, boolean occupying, String shelfNo, int layerNo,
                               String recipientId, Integer exceptionStatus, boolean refused) {
        boolean blocked() {
            return refused || exceptionStatus != null && exceptionStatus <= 1;
        }

        boolean ready() {
            return status == 0 && shelvedTime != null;
        }

        String location() {
            return RetentionSupport.location(shelfNo, layerNo, shelvedTime, occupying);
        }
    }

    private static BusinessException notReady() {
        return new BusinessException(404, PARCEL_NOT_READY, "请核对包裹编号和在库状态！");
    }

    private static BusinessException blocked() {
        return new BusinessException(409, RETENTION_BLOCKED, "请先核查拒收申请或调查记录！");
    }

    private ParcelState lock(String parcelId) {
        return db.query("""
                SELECT p.parcel_status,p.shelved_time,p.is_occupying,p.shelf_no,p.layer_no,p.recipient_id,
                       p.exception_status,
                       EXISTS(SELECT 1 FROM refusal_request r
                         WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS refused
                FROM parcel p WHERE p.parcel_id=? FOR UPDATE OF p
                """, (rs, n) -> new ParcelState(rs.getInt("parcel_status"),
                rs.getObject("shelved_time", LocalDateTime.class), rs.getBoolean("is_occupying"),
                rs.getString("shelf_no"), rs.getInt("layer_no"), rs.getString("recipient_id"),
                rs.getObject("exception_status", Integer.class), rs.getBoolean("refused")), parcelId)
                .stream().findFirst().orElse(null);
    }

    private PickupReceipt existing(String parcelId) {
        return db.query("""
                SELECT r.pickup_id,r.pickup_method,r.register_time,r.picker_relation,
                       EXISTS(SELECT 1 FROM exception_event e WHERE e.parcel_id=r.parcel_id
                         AND e.action='CLOSE' AND e.handling='LOST') AS lost
                FROM pickup_record r WHERE r.parcel_id=?
                """, (rs, n) -> {
            PickupReceipt receipt = new PickupReceipt(parcelId, rs.getLong("pickup_id"),
                    PickupReceipt.MethodEnum.fromValue(rs.getInt("pickup_method")),
                    RetentionSupport.offset(rs.getObject("register_time", LocalDateTime.class), clock),
                    PickupReceipt.SmsResultEnum.SKIPPED, PickupReceipt.AppResultEnum.SKIPPED,
                    rs.getBoolean("lost"));
            Integer relation = rs.getObject("picker_relation", Integer.class);
            if (relation != null) receipt.relation(PickupReceipt.RelationEnum.fromValue(relation));
            return receipt;
        }, parcelId).stream().findFirst().orElse(null);
    }

    private static ReviewResult existingResult(String parcelId, PickupReceipt receipt) {
        return new ReviewResult(ReviewResult.ResultEnum.EXISTING, parcelId).pickup(receipt);
    }

    ReviewResult review(String parcelId, PickupReview input, String operator) {
        if (input == null || input.getResult() == null) {
            throw new BusinessException(400, INVALID_REVIEW, "请选择核实结果！");
        }
        try {
            return switch (input.getResult()) {
                case ON_SHELF -> onShelf(parcelId);
                case TAKEN -> taken(parcelId, input, operator);
                case UNLOCATED -> unlocated(parcelId, input, operator);
            };
        } catch (BusinessException ex) {
            throw ex;
        } catch (DataAccessException | TransactionException ex) {
            log.error("漏扫核实办理失败 parcelId={}", parcelId, ex);
            throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
        }
    }

    private ReviewResult onShelf(String parcelId) {
        return tx.execute(status -> {
            ParcelState p = lock(parcelId);
            if (p == null) throw notReady();
            PickupReceipt receipt = existing(parcelId);
            if (receipt != null) return existingResult(parcelId, receipt);
            if (!p.ready()) throw notReady();
            if (p.blocked()) throw blocked();
            return new ReviewResult(ReviewResult.ResultEnum.ON_SHELF, parcelId).location(p.location());
        });
    }

    private ReviewResult taken(String parcelId, PickupReview input, String operator) {
        return tx.execute(status -> {
            ParcelState p = lock(parcelId);
            if (p == null) throw notReady();
            PickupReceipt receipt = existing(parcelId);
            if (receipt != null) return existingResult(parcelId, receipt);
            if (!p.ready()) throw notReady();
            if (p.blocked()) throw blocked();
            String raw = input.getPickerMobile() == null ? "" : input.getPickerMobile().strip();
            String mobile = raw.startsWith("+86") ? raw.substring(3).strip() : raw;
            String pickerId = null;
            Integer relation = null;
            if (!raw.isEmpty()) {
                if (mobile.isEmpty() || !mobile.matches("1[3-9][0-9]{9}")) {
                    throw new BusinessException(400, INVALID_PICKER_MOBILE, "请核对取件手机号，未知时留空！");
                }
                List<String> ids = db.queryForList("SELECT user_id FROM user_account WHERE mobile=?",
                        String.class, mobile);
                if (ids.isEmpty()) {
                    throw new BusinessException(400, INVALID_PICKER_MOBILE, "请核对取件手机号，未知时留空！");
                }
                pickerId = ids.getFirst();
                int expected = pickerId.equals(p.recipientId()) ? 0 : 1;
                Integer requested = input.getRelation() == null ? null : input.getRelation().getValue();
                if (requested != null && requested != expected) {
                    throw new BusinessException(400, INVALID_RELATION, "请核对取件人和取件关系！");
                }
                relation = expected;
            } else if (input.getRelation() != null) {
                throw new BusinessException(400, INVALID_RELATION, "请核对取件人和取件关系！");
            }
            String finalPicker = pickerId;
            Integer finalRelation = relation;
            PickupReceipt result;
            try {
                PickupOutbound service = outbound.orElseThrow(() ->
                        new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！"));
                result = service.supplement(parcelId, operator, finalPicker, finalRelation);
            } catch (BusinessException ex) {
                switch (ex.code()) {
                    case COUNT_MISMATCH, KIOSK_COUNT_MISMATCH ->
                            throw new BusinessException(409, COUNT_MISMATCH,
                                    "库位件数不符，请在盘点页按占用记录重算本层存量！");
                    case RETENTION_BLOCKED, PICKUP_BLOCKED, UNDER_INVESTIGATION, NOT_PICKABLE, STATUS_CONFLICT ->
                            throw new BusinessException(409, RETENTION_BLOCKED, "请先核查拒收申请或调查记录！");
                    case NOT_IN_STOCK, RETURNED_BEFORE, ALREADY_RETURNED, PARCEL_NOT_READY, PARCEL_NOT_FOUND,
                            PICKUP_NOT_FOUND -> throw notReady();
                    case INVALID_PICKER_MOBILE ->
                            throw new BusinessException(400, INVALID_PICKER_MOBILE, "请核对取件手机号，未知时留空！");
                    case INVALID_RELATION ->
                            throw new BusinessException(400, INVALID_RELATION, "请核对取件人和取件关系！");
                    default -> {
                        log.warn("补登出库失败 parcelId={} code={}", parcelId, ex.code());
                        throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
                    }
                }
            }
            if (result == null || result.getMethod() != PickupReceipt.MethodEnum.NUMBER_3
                    || result.getPickupId() == null || result.getRegisterTime() == null
                    || db.queryForList("""
                            SELECT 1 FROM pickup_record JOIN parcel USING(parcel_id)
                            WHERE parcel_id=? AND pickup_method=3 AND oper_id=?
                              AND picker_id IS NOT DISTINCT FROM ? AND picker_relation IS NOT DISTINCT FROM ?
                              AND parcel_status=2 AND NOT is_occupying
                            """, parcelId, operator, finalPicker, finalRelation).isEmpty()) {
                throw new BusinessException(500, RETENTION_FAILED, "提交失败，请重试！");
            }
            return new ReviewResult(ReviewResult.ResultEnum.SUPPLEMENTED, parcelId).pickup(result);
        });
    }

    private ReviewResult unlocated(String parcelId, PickupReview input, String operator) {
        try {
            return tx.execute(status -> {
                ParcelState p = lock(parcelId);
                if (p == null) throw notReady();
                PickupReceipt receipt = existing(parcelId);
                if (receipt != null) return existingResult(parcelId, receipt);
                if (!p.ready()) throw notReady();
                if (p.blocked()) throw blocked();
                String text = input.getDescription() == null ? "" : input.getDescription().strip();
                if (text.isEmpty()) {
                    throw new BusinessException(400, DESCRIPTION_REQUIRED, "请填写现场核查经过！");
                }
                try {
                    investigations.refer(parcelId, operator, text);
                } catch (RuntimeException ex) {
                    log.warn("异常受理失败 parcelId={}", parcelId, ex);
                    throw new BusinessException(500, REFERRAL_FAILED, "异常受理失败，请核对后重试！");
                }
                Integer exceptionStatus = db.queryForObject("SELECT exception_status FROM parcel WHERE parcel_id=?",
                        Integer.class, parcelId);
                ReviewResult result = new ReviewResult(ReviewResult.ResultEnum.REFERRED, parcelId);
                if (exceptionStatus != null) {
                    result.exceptionStatus(ReviewResult.ExceptionStatusEnum.fromValue(exceptionStatus));
                }
                return result;
            });
        } catch (BusinessException ex) {
            if (ex.code() == PARCEL_NOT_READY || ex.code() == RETENTION_BLOCKED
                    || ex.code() == REFERRAL_FAILED || ex.code() == DESCRIPTION_REQUIRED) {
                throw ex;
            }
            log.warn("异常转交失败 parcelId={} code={}", parcelId, ex.code());
            throw new BusinessException(500, REFERRAL_FAILED, "异常受理失败，请核对后重试！");
        } catch (DataAccessException | TransactionException ex) {
            log.error("异常转交失败 parcelId={}", parcelId, ex);
            throw new BusinessException(500, REFERRAL_FAILED, "异常受理失败，请核对后重试！");
        }
    }
}
