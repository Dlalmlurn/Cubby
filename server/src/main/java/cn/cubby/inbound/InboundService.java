package cn.cubby.inbound;

import cn.cubby.account.PickupNotices;
import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import cn.cubby.common.external.SmsDelivery;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.api.model.ShelvingResult.*;
import static cn.cubby.common.ErrorCode.*;

@Service
@EnableConfigurationProperties(InboundService.Settings.class)
class InboundService {
    @ConfigurationProperties("cubby.inbound")
    record Settings(int keepHours, int remindAfterHours, List<String> carriers) {
        Settings {
            if (keepHours < 1 || remindAfterHours < 1 || remindAfterHours > keepHours)
                throw new IllegalArgumentException("首次提醒须在保管时限内");
        }
    }

    private final JdbcTemplate db;
    private final Clock clock;
    private final Settings settings;
    private final TransactionTemplate tx;
    private final InboundPhotos photos;
    private final ParcelLedger ledger;
    private final PickupNotices notices;
    private final SmsDelivery sms;

    InboundService(JdbcTemplate db, Clock clock, Settings settings, TransactionTemplate tx, InboundPhotos photos,
                   ParcelLedger ledger, PickupNotices notices, SmsDelivery sms) {
        this.db = db;
        this.clock = clock;
        this.settings = settings;
        this.tx = tx;
        this.photos = photos;
        this.ledger = ledger;
        this.notices = notices;
        this.sms = sms;
    }

    ParcelsPost201Response register(InboundRequest input, String operator) {
        String carrier = input.getCarrierName().getValue();
        if (!settings.carriers().contains(carrier))
            throw new BusinessException(400, INVALID_CARRIER, "请从列表中选择快递公司！");
        String waybill = input.getWaybillNo().strip();
        if (waybill.isEmpty() || waybill.codePointCount(0,waybill.length()) > 64)
            throw new BusinessException(400, INVALID_WAYBILL, "请重新扫描快递单号！");
        String mobile = input.getRecipientMobile().strip().replaceFirst("^\\+86", "");
        if (!mobile.matches("[0-9]{11}")) throw new BusinessException(400, INVALID_MOBILE, "请输入 11 位数字的收件人手机号！");
        if (!mobile.matches("1[3-9][0-9]{9}")) throw new BusinessException(400, INVALID_PREFIX, "手机号段有误，请核对面单！");
        if (input.getShelfNo() == null || input.getLayerNo() == null)
            throw new BusinessException(400, LOCATION_REQUIRED, "请先选择货架号和层号！");

        checkHistory(carrier, waybill, Boolean.TRUE.equals(input.getRedeliveryConfirmed()));
        var refs = input.getPhotoRefs() == null ? List.<String>of() : input.getPhotoRefs();
        int packaging = input.getPackagingStatus().getValue();
        if (packaging == 1 && refs.isEmpty()) throw new BusinessException(400, PHOTO_REQUIRED, "请补拍并上传破损照片！");
        refs.forEach(photos::verify);
        for (int attempt = 0; ; attempt++) {
            try {
                return tx.execute(status -> {
                    String shelf = input.getShelfNo();
                    int layer = input.getLayerNo();
                    String suffix = suffix(shelf, layer, true);
                    var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
                    String id = db.queryForObject("""
                            INSERT INTO parcel(carrier_name,waybill_no,recipient_mobile,recipient_id,shelf_no,layer_no,
                                packaging_status,pickup_suffix,inbound_oper_id,inbound_time,keep_hours,expire_time,remind_time)
                            VALUES (?,?,?,(SELECT user_id FROM user_account WHERE mobile=?),?,?,?,?,?,?,?,?,?)
                            RETURNING parcel_id
                            """, String.class, carrier,waybill,mobile,mobile,shelf,layer,packaging,suffix,operator,now,
                            settings.keepHours(),now.plusHours(settings.keepHours()),now.plusHours(settings.remindAfterHours()));
                    for (String ref : refs) {
                        db.update("INSERT INTO inbound_photo(parcel_id,photo_ref,photo_time) VALUES (?,?,?)", id, ref, now);
                    }
                    var parcel = ledger.find(id,false);
                    return new ParcelsPost201Response(parcel, label(parcel));
                });
            } catch (DuplicateKeyException conflict) {
                // 已回滚。在新的快照查并发登记；只有同层占号冲突才重新加锁取号。
                String reason = conflict.getMostSpecificCause().getMessage();
                if (reason.contains("ux_parcel_waybill")) checkHistory(carrier,waybill,false);
                if (!reason.contains("ux_parcel_pickup") || attempt >= 2) throw conflict;
            }
        }
    }

    private String displayTime(LocalDateTime time) {
        return ledger.time(time).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }

    private void checkHistory(String carrier, String waybill, boolean confirmed) {
        var previous = ledger.latest(carrier, waybill);
        if (previous == null) return;
        var data = Map.of("parcel",previous);
        switch (previous.getParcelStatus().getValue()) {
            case 0 -> throw new BusinessException(409,DUPLICATE_WAYBILL,"该快递单号已登记入库，请勿重复扫描！",data);
            case 2 -> {
                var dates = db.queryForList("SELECT register_time FROM pickup_record WHERE parcel_id=?",
                        LocalDateTime.class, previous.getParcelId());
                String time = dates.isEmpty() ? "" : "于" + displayTime(dates.getFirst());
                throw new BusinessException(409,WAYBILL_PICKED_UP,
                        "该运单已" + time + "出库，不能重新入库，请交还快递员核查！",data);
            }
            case 3 -> {
                if (!confirmed) {
                    var time = db.queryForObject("SELECT return_time FROM parcel WHERE parcel_id=?",
                            LocalDateTime.class, previous.getParcelId());
                    throw new BusinessException(409,RETURNED_BEFORE,
                            "该运单曾于" + displayTime(time) + "退回，是否按再次到件登记？",data);
                }
            }
        }
    }

    private int layerCount(String shelf, int layer, boolean lock) {
        var counts = db.queryForList("SELECT stored_count FROM shelf_location WHERE shelf_no=? AND layer_no=?"
                + (lock ? " FOR UPDATE" : ""), Integer.class, shelf,layer);
        if (counts.isEmpty()) throw new BusinessException(404,SHELF_NOT_FOUND,"库位不存在，请核对货架号和层号！");
        return counts.getFirst();
    }

    String suffix(String shelf, int layer, boolean lock) {
        layerCount(shelf,layer,lock);
        var used = new BitSet(10000);
        db.query("SELECT pickup_suffix FROM parcel WHERE shelf_no=? AND layer_no=? AND parcel_status=0",
                rs -> { used.set(rs.getInt(1)); }, shelf,layer);
        int free = used.nextClearBit(0);
        if (free >= 10000) throw new BusinessException(409,SUFFIX_EXHAUSTED,"本层编号已用尽，请换层或等待编号释放！");
        return String.format(Locale.ROOT,"%04d",free);
    }

    PickupLabel label(InboundParcel parcel) {
        if (parcel.getParcelStatus().getValue() != 0)
            throw new BusinessException(409,NOT_IN_STOCK,"未找到在库包裹，请核对包裹编号！");
        return new PickupLabel(parcel.getPickupCode(),parcel.getShelfNo(),parcel.getLayerNo());
    }

    private record Receipt(ShelvingResult result, String mobile, String content) {}

    ShelvingResult shelve(String id, ParcelsParcelIdShelvingPostRequest actual) {
        var receipt = tx.execute(status -> occupy(id, actual));
        if (receipt.mobile() != null) {
            receipt.result().smsResult(sms.send(receipt.mobile(), receipt.content()) ? SmsResultEnum.SENT : SmsResultEnum.FAILED);
        }
        return receipt.result();
    }

    private Receipt occupy(String id, ParcelsParcelIdShelvingPostRequest actual) {
        var parcel = ledger.find(id,true);
        var location = label(parcel);
        if (!location.getShelfNo().equals(actual.getActualShelfNo()) || !location.getLayerNo().equals(actual.getActualLayerNo()))
            throw new BusinessException(409,LOCATION_MISMATCH,"上架位置与登记库位不符，请按标签重新放置！");
        int count = layerCount(location.getShelfNo(),location.getLayerNo(),true);
        if (parcel.getShelvedTime() != null)
            return new Receipt(new ShelvingResult(id,ResultEnum.ALREADY_SHELVED,parcel.getShelvedTime(),
                    parcel.getIsOccupying(),count,SmsResultEnum.SKIPPED,AppResultEnum.SKIPPED),null,null);

        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (now.isBefore(parcel.getInboundTime().toLocalDateTime())) now = parcel.getInboundTime().toLocalDateTime();
        db.update("UPDATE parcel SET shelved_time=?,is_occupying=true WHERE parcel_id=?", now,id);
        db.update("UPDATE shelf_location SET stored_count=stored_count+1 WHERE shelf_no=? AND layer_no=?",
                location.getShelfNo(),location.getLayerNo());
        var result = new ShelvingResult(id,ResultEnum.SHELVED,ledger.time(now),true,count+1,
                SmsResultEnum.SKIPPED,AppResultEnum.SKIPPED);
        boolean blocked = db.queryForObject("""
                SELECT coalesce(exception_status,2) IN (0,1) OR EXISTS
                  (SELECT 1 FROM refusal_request r WHERE r.parcel_id=p.parcel_id AND withdrawn_time IS NULL)
                FROM parcel p WHERE parcel_id=?
                """, Boolean.class, id);
        if (blocked) return new Receipt(result,null,null);
        String content = PickupNotices.text(location.getPickupCode(),location.getShelfNo(),location.getLayerNo(),true);
        if (parcel.getRecipientId() == null) result.appResult(AppResultEnum.PENDING_BINDING);
        else {
            notices.record(id,parcel.getRecipientId(),content);
            result.appResult(AppResultEnum.RECORDED);
        }
        return new Receipt(result,parcel.getRecipientMobile(),content);
    }
}
