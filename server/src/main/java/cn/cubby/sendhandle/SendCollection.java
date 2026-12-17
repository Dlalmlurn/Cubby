package cn.cubby.sendhandle;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import cn.cubby.common.external.SmsDelivery;
import cn.cubby.common.external.SmsService;
import cn.cubby.common.external.TrackingService;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import static cn.cubby.api.model.SendHandover.SmsEnum.*;
import static cn.cubby.api.model.SendTracking.TrackingStatusEnum.*;
import static cn.cubby.common.ErrorCode.*;

@Service
class SendCollection {
    private final SendLedger ledger;
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final TrackingService tracking;
    private final SmsService sms;
    private final int timeout;

    SendCollection(SendLedger ledger, JdbcTemplate db, TransactionTemplate tx, TrackingService tracking,
                   SmsService sms, @Value("${cubby.mock.sms-timeout-ms}") int timeout) {
        this.ledger = ledger;
        this.db = db;
        this.tx = tx;
        this.tracking = tracking;
        this.sms = sms;
        this.timeout = timeout;
    }

    private record Handover(SendHandover result, String mobile, String message) {}

    SendHandover collect(String id, SendCollect input) {
        long start = System.nanoTime();
        var handover = tx.execute(status -> recordHandover(id, input));
        var result = handover.result();
        if (result.getRepeated()) return result;
        // 事务已提交。为响应序列化留出时间，剩余预算短于短信配置时缩短等待。
        int remaining = (int)Math.max(0, 1900 - TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start));
        var delivery = new SmsDelivery(sms, Math.min(timeout, remaining));
        return result.sms(delivery.send(handover.mobile(), handover.message()) ? SENT : FAILED);
    }

    private Handover recordHandover(String id, SendCollect input) {
        var order = ledger.lock(id);
        String bill = order.getWaybillNo();
        var carrier = order.getCarrierName();
        if (bill == null || order.getPayTime() == null) throw incomplete();
        if (!carrier.getValue().equals(input.getCarrierName()) || input.getWaybillNo() == null
                || !bill.equals(input.getWaybillNo().strip()))
            throw new BusinessException(409, WAYBILL_MISMATCH, "面单与订单不符，请重新核对！");
        if (order.getOrderStatus().getValue() == 2)
            return new Handover(new SendHandover(id, carrier, bill, order.getCollectTime(), true, REPEATED), null, null);
        var now = ledger.now();
        if (!Boolean.TRUE.equals(input.getReceived()) || now.isBefore(order.getPayTime())) throw incomplete();
        db.update("UPDATE send_order SET order_status=2,collect_time=? WHERE order_id=?", now.toLocalDateTime(), id);
        String message = carrier.getValue() + " 运单 " + bill + " 已揽收。";
        ledger.notice(id, "SEND_COLLECTED", "寄件已揽收", message, now);
        return new Handover(new SendHandover(id, carrier, bill, now, false, FAILED), order.getSenderMobile(), message);
    }

    private BusinessException incomplete() {
        return new BusinessException(409, HANDOVER_INCOMPLETE, "请核对支付结果、运单和实物接收情况！");
    }

    SendTracking track(String id, String user) {
        var order = ledger.mine(id, user, false);
        if (order.getOrderStatus().getValue() != 2) throw new BusinessException(409, NOT_COLLECTED, "揽收后可查看物流。");
        var result = new SendTracking(order.getCarrierName(), order.getWaybillNo(), SendTracking.OrderStatusEnum.NUMBER_2,
                UNAVAILABLE, List.of());
        try {
            var events = tracking.query(order.getCarrierName().getValue(), order.getWaybillNo());
            return result.trackingStatus(events.isEmpty() ? EMPTY : OK).events(events);
        } catch (RuntimeException failure) {
            return result;
        }
    }
}
