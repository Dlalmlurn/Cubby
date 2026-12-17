package cn.cubby.account;

import cn.cubby.common.external.SmsDelivery;
import java.time.Clock;
import java.time.LocalDateTime;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** 由业务模块在写入状态后、提交前调用。收件人和短信号码只从原始业务记录读取。 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class BusinessNotices {
    public enum OrderEvent { SEND_PAYMENT_DUE, SEND_COLLECTED, SEND_TIMEOUT_CANCELLED }
    private final JdbcTemplate db;
    private final Clock clock;
    private final SmsDelivery sms;

    BusinessNotices(JdbcTemplate db, Clock clock, SmsDelivery sms) {
        this.db = db;
        this.clock = clock;
        this.sms = sms;
    }

    public long order(String id, OrderEvent event) {
        var order = db.queryForMap("SELECT * FROM send_order WHERE order_id=? FOR UPDATE",id);
        int state = ((Number)order.get("order_status")).intValue();
        String title;
        String text;
        switch (event) {
            case SEND_PAYMENT_DUE -> {
                if (state != 0 || order.get("actual_fee") == null) throw new IllegalStateException("尚未确认运费");
                title = "寄件待支付";
                text = "应付运费 " + order.get("actual_fee") + " 元";
            }
            case SEND_COLLECTED -> {
                if (state != 2) throw new IllegalStateException("尚未揽收");
                title = "已揽收";
                text = order.get("carrier_name") + "，运单号 " + order.get("waybill_no");
            }
            case SEND_TIMEOUT_CANCELLED -> {
                if (state != 3 || ((Number)order.get("cancel_reason")).intValue() != 1)
                    throw new IllegalStateException("未超时取消");
                title = "订单已取消";
                text = "超时未到站，订单自动取消";
            }
            default -> throw new IllegalArgumentException();
        }
        String content = "订单 " + id + "，" + title + "，" + text;
        return save(event + ":" + id,(String)order.get("sender_id"),null,id,title,content,
                event == OrderEvent.SEND_PAYMENT_DUE ? null : (String)order.get("sender_mobile"));
    }

    /** B02 首次出库后调用。未绑定的包裹没有 App 接收人，仅在新登记时发短信。 */
    public Long pickedUp(String parcelId, boolean lost) {
        var row = db.queryForMap("""
                SELECT p.recipient_id,p.recipient_mobile,p.carrier_name,right(p.waybill_no,4) tail,
                       r.pickup_method,r.register_time,r.picker_relation FROM parcel p
                JOIN pickup_record r USING(parcel_id) WHERE parcel_id=? AND parcel_status=2 FOR UPDATE OF p
                """,parcelId);
        int method = ((Number)row.get("pickup_method")).intValue();
        if (lost && method != 3) throw new IllegalStateException("确认丢失只允许补登");
        String action = lost ? "确认丢失" : switch (method) {
            case 0 -> "自助出库";
            case 1 -> "工作人员扫码出库";
            default -> "补登出库";
        };
        String relation = row.get("picker_relation")==null ? "" :
                ((Number)row.get("picker_relation")).intValue()==0 ? "（本人）" : "（代取）";
        String content = row.get("carrier_name") + " 运单尾号 " + row.get("tail") + "，包裹 " + parcelId
                + "，" + action + relation + "，" + row.get("register_time");
        String mobile = (String)row.get("recipient_mobile");
        if (row.get("recipient_id") == null) {
            afterCommit(mobile,content);
            return null;
        }
        return save("PICKED_UP:" + parcelId,(String)row.get("recipient_id"),parcelId,null,action,content,mobile);
    }

    private long save(String key, String user, String parcel, String order, String title, String content, String mobile) {
        var ids = db.queryForList("""
                INSERT INTO notice_message(event_key,recipient_id,parcel_id,order_id,title,content,created_time)
                VALUES (?,?,?,?,?,?,?) ON CONFLICT(event_key) DO NOTHING RETURNING message_id
                """,Long.class,key,user,parcel,order,title,content,LocalDateTime.now(clock).withNano(0));
        if (ids.isEmpty()) return db.queryForObject("""
                SELECT message_id FROM notice_message WHERE event_key=? AND recipient_id=?
                AND parcel_id IS NOT DISTINCT FROM ? AND order_id IS NOT DISTINCT FROM ?
                """,Long.class,key,user,parcel,order);
        if (mobile != null) afterCommit(mobile,content);
        return ids.getFirst();
    }

    private void afterCommit(String mobile, String text) {
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() { sms.send(mobile,text); }
        });
    }
}
