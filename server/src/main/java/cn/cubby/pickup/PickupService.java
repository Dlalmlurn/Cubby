package cn.cubby.pickup;

import cn.cubby.account.IdentityCodes;
import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import cn.cubby.common.external.SmsDelivery;
import cn.cubby.retention.PickupOutbound;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.core.io.Resource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

import static cn.cubby.common.ErrorCode.*;

/**
 * B 取件与出库登记：B01 双码核验与扫码出库、B02 出库登记与库位释放。
 * 同时为 C02、F02 提供方式 3 补登和出库照片读取。
 */
@Service
public class PickupService implements PickupOutbound {
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String PARCEL_SELECT = """
            SELECT p.parcel_id,p.carrier_name,p.waybill_no,p.pickup_code,p.recipient_id,p.recipient_mobile,
                   p.parcel_status,p.shelf_no,p.layer_no,p.shelved_time IS NOT NULL AS shelved,p.is_occupying,
                   p.exception_status,
                   EXISTS (SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND r.withdrawn_time IS NULL) AS refused
            FROM parcel p
            """;

    /** 办理人：device 为终端会话，id 为设备或经办人编号，terminal 为该端本次上岗/终端会话标识。 */
    public record Actor(boolean device, String id, String terminal) {}

    private record Parcel(String id, String carrier, String waybill, String code, String recipientId,
                          String recipientMobile, int status, String shelf, int layer, boolean shelved,
                          boolean occupying, Integer exceptionStatus, boolean refused) {}

    private record Existing(Long pickupId, String parcelId, String pickerId, int method, String photoRef,
                          Integer relation, LocalDateTime registerTime, String operId) {}

    private final JdbcTemplate db;
    private final Clock clock;
    private final TransactionTemplate tx;
    private final IdentityCodes codes;
    private final PickupPhotos photos;
    private final SmsDelivery sms;

    public PickupService(JdbcTemplate db, Clock clock, TransactionTemplate tx, IdentityCodes codes,
                         PickupPhotos photos, SmsDelivery sms) {
        this.db = db;
        this.clock = clock;
        this.tx = tx;
        this.codes = codes;
        this.photos = photos;
        this.sms = sms;
    }

    // ------------------------------------------------------------ B01 定位

    public PickupTarget lookup(PickupLookup input, Actor actor) {
        if (input == null) throw invalidLookup();
        String code = strip(input.getPickupCode());
        String waybill = strip(input.getWaybillNo());
        Parcel p;
        if (!code.isEmpty()) {
            p = first(PARCEL_SELECT + " WHERE p.pickup_code=? AND p.parcel_status=0", code);
        } else if (!actor.device() && input.getCarrierName() != null && !waybill.isEmpty()) {
            p = first(PARCEL_SELECT + " WHERE p.carrier_name=? AND p.waybill_no=? AND p.parcel_status=0",
                    input.getCarrierName().getValue(), waybill);
        } else {
            throw invalidLookup();
        }
        checkPickable(p);
        String location = p.occupying() ? p.shelf() + " 号货架第 " + p.layer() + " 层" : "超期区";
        String tail = p.waybill().length() > 4 ? p.waybill().substring(p.waybill().length() - 4) : p.waybill();
        return new PickupTarget(p.id(), p.code(), location, InboundCarrier.fromValue(p.carrier()), tail);
    }

    private static BusinessException invalidLookup() {
        return new BusinessException(400, INVALID_LOOKUP, "请重扫取件码或到柜台核对运单！");
    }

    // ------------------------------------------------------------ B01 拍照

    public String storePhoto(String parcelId, Actor actor, MultipartFile photo) {
        Parcel p = first(PARCEL_SELECT + " WHERE p.parcel_id=?", strip(parcelId));
        checkPickable(p);
        return photos.store(p.id(), actor.terminal(), photo);
    }

    // ------------------------------------------------------------ B01 提交 → B02

    public Submission submit(Pickup input, Actor actor) {
        if (input == null) throw invalidPickup();
        String parcelId = strip(input.getParcelId());
        String pickupCode = strip(input.getPickupCode());
        String photoRef = strip(input.getPhotoRef());
        if (parcelId.isEmpty() || pickupCode.isEmpty()) throw invalidPickup();
        if (!Boolean.TRUE.equals(input.getMatched()))
            throw new BusinessException(400, PARCEL_MISMATCH, "取件码与包裹不匹配，请联系工作人员处理");
        String picker = codes.verify(input.getIdentityCode());
        if (photoRef.isEmpty()) throw PickupPhotos.invalid();
        photos.verify(parcelId, actor.terminal(), photoRef);

        var smsResult = new AtomicReference<>(PickupReceipt.SmsResultEnum.SKIPPED);
        PickupReceipt[] holder = new PickupReceipt[1];
        try {
            tx.execute(status -> {
                holder[0] = register(parcelId, pickupCode, picker, photoRef, actor, smsResult);
                return null;
            });
        } catch (DuplicateKeyException conflict) {
            Existing existing = record(parcelId);
            if (existing == null) throw new BusinessException(500, PICKUP_FAILED, "出库登记失败，请重试！");
            return new Submission(receipt(existing, PickupReceipt.SmsResultEnum.SKIPPED, PickupReceipt.AppResultEnum.SKIPPED), false);
        }
        holder[0].smsResult(smsResult.get());
        return new Submission(holder[0], smsResult.get() != PickupReceipt.SmsResultEnum.SKIPPED);
    }

    /** 首次登记返回 201，重复提交返回原回执为 200。 */
    public record Submission(PickupReceipt receipt, boolean first) {}

    private static BusinessException invalidPickup() {
        return new BusinessException(400, INVALID_PICKUP, "出库资料不完整，请重新核验！");
    }

    /** B02：按包裹编号登记出库，每件最多一条记录。 */
    private PickupReceipt register(String parcelId, String pickupCode, String picker, String photoRef,
                                   Actor actor, AtomicReference<PickupReceipt.SmsResultEnum> smsResult) {
        Parcel p = lockParcel(parcelId);
        Existing existing = record(parcelId);
        if (existing != null) {
            return receipt(existing, PickupReceipt.SmsResultEnum.SKIPPED, PickupReceipt.AppResultEnum.SKIPPED);
        }
        checkPickable(p);
        if (!pickupCode.equals(p.code()))
            throw new BusinessException(400, PARCEL_MISMATCH, "取件码与包裹不匹配，请联系工作人员处理");

        int method = actor.device() ? 0 : 1;
        String oper = actor.device() ? null : actor.id();
        int relation = p.recipientId() != null && p.recipientId().equals(picker) ? 0 : 1;
        boolean occupying = p.occupying();
        if (occupying) verifyLayer(p, actor.device());
        applyRelease(p, occupying, actor.device());

        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        long pickupId = db.queryForObject("""
                INSERT INTO pickup_record(parcel_id,picker_id,pickup_method,photo_ref,picker_relation,register_time,oper_id)
                VALUES (?,?,?,?,?,?,?) RETURNING pickup_id
                """, Long.class, p.id(), picker, method, photoRef, relation, now, oper);
        boolean recorded = false;
        String content = noticeText(p, now, method, relation, false);
        if (p.recipientId() != null) recorded = recordMessage(p.id(), p.recipientId(), content, now);
        scheduleSms(smsResult, p.recipientMobile(), content);
        return new PickupReceipt(p.id(), pickupId, PickupReceipt.MethodEnum.fromValue(method), time(now),
                PickupReceipt.SmsResultEnum.SKIPPED,
                recorded ? PickupReceipt.AppResultEnum.RECORDED : PickupReceipt.AppResultEnum.SKIPPED,
                confirmedLost(p.id())).relation(PickupReceipt.RelationEnum.fromValue(relation));
    }

    // ------------------------------------------------------------ B02 供 C02、F02 补登（方式 3）

    @Transactional(propagation = Propagation.MANDATORY)
    public void supplement(String parcelId, String operator, String picker, Integer relation, boolean lost, String basis) {
        Parcel p = lockForSupplement(parcelId, operator, picker, relation);
        registerSupplement(p, operator, picker, relation, lost, new AtomicReference<>(PickupReceipt.SmsResultEnum.SKIPPED));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public PickupReceipt supplement(String parcelId, String operator, String picker, Integer relation,
                                    AtomicReference<PickupReceipt.SmsResultEnum> smsResult) {
        Parcel p = lockForSupplement(parcelId, operator, picker, relation);
        // 仅 F02 结案可处理调查中、拒收或确认丢失的未上架件。
        checkPickable(p);
        return registerSupplement(p, operator, picker, relation, false, smsResult);
    }

    private Parcel lockForSupplement(String parcelId, String operator, String picker, Integer relation) {
        if (parcelId == null || operator == null) throw flowFailed();
        if (picker == null ? relation != null : relation == null) throw flowFailed();
        Parcel p = lockParcel(parcelId);
        if (p == null || p.status() != 0 || record(parcelId) != null) throw flowFailed();
        return p;
    }

    private PickupReceipt registerSupplement(Parcel p, String operator, String picker, Integer relation, boolean lost,
                                             AtomicReference<PickupReceipt.SmsResultEnum> smsResult) {
        if (p.occupying()) verifyLayer(p, false);
        applyRelease(p, p.occupying(), false);

        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        long pickupId = db.queryForObject("""
                INSERT INTO pickup_record(parcel_id,picker_id,pickup_method,photo_ref,picker_relation,register_time,oper_id)
                VALUES (?,?,3,NULL,?,?,?) RETURNING pickup_id
                """, Long.class, p.id(), picker, relation, now, operator);
        String content = noticeText(p, now, 3, relation, lost);
        boolean recorded = p.recipientId() != null && recordMessage(p.id(), p.recipientId(), content, now);
        scheduleSms(smsResult, p.recipientMobile(), content);
        var receipt = new PickupReceipt(p.id(), pickupId, PickupReceipt.MethodEnum.NUMBER_3, time(now),
                PickupReceipt.SmsResultEnum.SKIPPED,
                recorded ? PickupReceipt.AppResultEnum.RECORDED : PickupReceipt.AppResultEnum.SKIPPED, lost);
        if (relation != null) receipt.relation(PickupReceipt.RelationEnum.fromValue(relation));
        return receipt;
    }

    private static BusinessException flowFailed() {
        return new BusinessException(409, FLOW_FAILED, "未能登记处理结果，请复核流转方式和凭据！");
    }

    // ------------------------------------------------------------ B02 共用步骤

    private void checkPickable(Parcel p) {
        if (p == null || p.status() != 0 || !p.shelved())
            throw new BusinessException(404, NOT_PICKABLE, "该包裹不在库待取状态，请联系工作人员！");
        if (blocked(p))
            throw new BusinessException(409, PICKUP_BLOCKED, "包裹正在办理拒收或调查，请联系工作人员！");
    }

    private static boolean blocked(Parcel p) {
        return p.refused() || p.exceptionStatus() != null && (p.exceptionStatus() == 0 || p.exceptionStatus() == 1);
    }

    private Parcel lockParcel(String parcelId) {
        return first(PARCEL_SELECT + " WHERE p.parcel_id=? FOR UPDATE OF p", parcelId);
    }

    private Parcel first(String sql, Object... args) {
        return db.query(sql, this::map, args).stream().findFirst().orElse(null);
    }

    private Parcel map(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        return new Parcel(rs.getString("parcel_id"), rs.getString("carrier_name"), rs.getString("waybill_no"),
                rs.getString("pickup_code"), rs.getString("recipient_id"), rs.getString("recipient_mobile"),
                rs.getInt("parcel_status"), rs.getString("shelf_no"), rs.getInt("layer_no"),
                rs.getBoolean("shelved"), rs.getBoolean("is_occupying"),
                rs.getObject("exception_status", Integer.class), rs.getBoolean("refused"));
    }

    private Existing record(String parcelId) {
        return db.query("""
                SELECT pickup_id,parcel_id,picker_id,pickup_method,photo_ref,picker_relation,register_time,oper_id
                FROM pickup_record WHERE parcel_id=?
                """, (rs, n) -> new Existing(rs.getLong("pickup_id"), rs.getString("parcel_id"), rs.getString("picker_id"),
                rs.getInt("pickup_method"), rs.getString("photo_ref"), rs.getObject("picker_relation", Integer.class),
                rs.getObject("register_time", LocalDateTime.class), rs.getString("oper_id")), parcelId)
                .stream().findFirst().orElse(null);
    }

    /** 锁定原层，核对存量与占用标记为真的件数。 */
    private void verifyLayer(Parcel p, boolean kiosk) {
        var counts = db.queryForList("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=? FOR UPDATE",
                Integer.class, p.shelf(), p.layer());
        if (counts.isEmpty()) throw new BusinessException(500, PICKUP_FAILED, "出库登记失败，请重试！");
        int stored = counts.getFirst();
        int counted = db.queryForObject("SELECT count(*) FROM parcel WHERE shelf_no=? AND layer_no=? AND is_occupying",
                Integer.class, p.shelf(), p.layer());
        if (stored <= 0 || stored != counted) throw countMismatch(kiosk);
    }

    private static BusinessException countMismatch(boolean kiosk) {
        return kiosk
                ? new BusinessException(409, KIOSK_COUNT_MISMATCH, "暂时无法办理，请到柜台处理！")
                : new BusinessException(409, COUNT_MISMATCH, "库位件数不符，请在盘点页按占用记录重算本层存量！");
    }

    private void applyRelease(Parcel p, boolean occupying, boolean kiosk) {
        int updated = db.update("UPDATE parcel SET parcel_status=2,is_occupying=false WHERE parcel_id=? AND parcel_status=0", p.id());
        if (updated != 1) throw new BusinessException(500, PICKUP_FAILED, "出库登记失败，请重试！");
        if (!occupying) return;
        int changed = db.update("UPDATE shelf_location SET stored_count=stored_count-1 WHERE shelf_no=? AND layer_no=? AND stored_count>0",
                p.shelf(), p.layer());
        if (changed != 1) throw countMismatch(kiosk);
    }

    private static String noticeText(Parcel p, LocalDateTime time, int method, Integer relation, boolean lost) {
        String tail = p.waybill().length() > 4 ? p.waybill().substring(p.waybill().length() - 4) : p.waybill();
        String way = switch (method) { case 0 -> "自助扫码"; case 1 -> "工作人员扫码"; default -> "工作人员补登"; };
        String rel = relation == null ? "取件关系未知" : relation == 0 ? "本人取件" : "非本人代取";
        String at = time.format(TIME);
        return lost
                ? "【出库通知】" + p.carrier() + "，单号尾号 " + tail + "，登记时间 " + at + "，确认丢失（方式：" + way + "）。"
                : "【出库通知】" + p.carrier() + "，单号尾号 " + tail + "，登记时间 " + at + "，方式：" + way + "，" + rel + "。";
    }

    private boolean recordMessage(String parcelId, String recipientId, String content, LocalDateTime now) {
        String key = "PICKED_UP:" + parcelId;
        int inserted = db.update("""
                INSERT INTO notice_message(event_key,recipient_id,parcel_id,title,content,created_time)
                VALUES (?,?,?,'出库通知',?,?) ON CONFLICT (event_key) DO NOTHING
                """, key, recipientId, parcelId, content, now);
        if (inserted == 0 && db.queryForList(
                "SELECT 1 FROM notice_message WHERE event_key=? AND recipient_id=? AND parcel_id=?",
                key, recipientId, parcelId).isEmpty()) throw new IllegalStateException("出库消息归属冲突");
        return inserted == 1;
    }

    /** 首次登记或补登在事务提交成功后发送一次短信；失败只记日志，不自动重发。 */
    private void scheduleSms(AtomicReference<PickupReceipt.SmsResultEnum> result, String mobile, String content) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            result.set(sms.send(mobile, content) ? PickupReceipt.SmsResultEnum.SENT : PickupReceipt.SmsResultEnum.FAILED);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                result.set(sms.send(mobile, content)
                        ? PickupReceipt.SmsResultEnum.SENT : PickupReceipt.SmsResultEnum.FAILED);
            }
        });
    }

    private PickupReceipt receipt(Existing rec, PickupReceipt.SmsResultEnum smsResult, PickupReceipt.AppResultEnum appResult) {
        var receipt = new PickupReceipt(rec.parcelId(), rec.pickupId(), PickupReceipt.MethodEnum.fromValue(rec.method()),
                time(rec.registerTime()), smsResult, appResult, confirmedLost(rec.parcelId()));
        if (rec.relation() != null) receipt.relation(PickupReceipt.RelationEnum.fromValue(rec.relation()));
        return receipt;
    }

    private boolean confirmedLost(String parcelId) {
        return Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (SELECT 1 FROM exception_event e WHERE e.parcel_id=? AND e.action='CLOSE' AND e.handling='LOST')
                """, Boolean.class, parcelId));
    }

    private OffsetDateTime time(LocalDateTime value) {
        return value == null ? null : value.atZone(clock.getZone()).toOffsetDateTime();
    }

    private static String strip(String value) { return value == null ? "" : value.strip(); }

    // ------------------------------------------------------------ 出库照片读取（F02 核对原照片）

    public ResponseEntity<Resource> photo(String parcelId, String ref) {
        return photos.read(photos.verify(parcelId, null, ref));
    }
}

