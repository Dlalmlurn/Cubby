package cn.cubby.sendhandle;

import cn.cubby.api.model.*;
import cn.cubby.common.BusinessException;
import cn.cubby.common.external.PaymentService;
import cn.cubby.common.external.WaybillService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Map;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

@Service
class SendHandling {
    private final SendLedger ledger;
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final PaymentService payments;
    private final WaybillService waybills;

    SendHandling(SendLedger ledger, JdbcTemplate db, ObjectMapper json, PaymentService payments, WaybillService waybills) {
        this.ledger = ledger;
        this.db = db;
        this.json = json;
        this.payments = payments;
        this.waybills = waybills;
    }

    private void requirePending(SendOrder order) {
        int status = order.getOrderStatus().getValue();
        if (status != 0) {
            String name = switch (status) {
                case 1 -> "已支付";
                case 2 -> "已揽收";
                case 3 -> "已取消";
                default -> "已拒收";
            };
            throw new BusinessException(409, STATUS_CONFLICT, "当前状态为" + name + "，不能重复办理！",
                    Map.of("orderStatus", status));
        }
    }

    @Transactional
    public SendOrder arrive(String code) {
        var order = ledger.scan(code);
        requirePending(order);
        if (order.getArrivalTime() != null) return order;
        var now = ledger.now();
        if (now.isBefore(order.getOrderTime()) || !now.isBefore(order.getArrivalDeadline()))
            throw new BusinessException(409, ARRIVAL_EXPIRED, "已过到站期限，请重新下单！");
        db.update("UPDATE send_order SET arrival_time=? WHERE order_id=?", now.toLocalDateTime(), order.getOrderId());
        return order.arrivalTime(now);
    }

    @Transactional
    public SendOrder inspect(String id, SendInspection input) {
        var order = ledger.lock(id);
        requirePending(order);
        if (order.getArrivalTime() == null) throw new BusinessException(409, NOT_ARRIVED, "请先扫描寄件码登记到站！");
        if (order.getActualFee() != null)
            throw new BusinessException(409, ALREADY_PRICED, "运费已确认，请核对原金额！", Map.of("actualFee", order.getActualFee()));
        int identity = result(input.getIdentityResult());
        Integer inspection = identity == 1 ? result(input.getInspectionResult()) : null;
        Charge charge = null;
        if (Integer.valueOf(1).equals(inspection)) {
            charge = Charge.parse(input.getActualWeight(), input.getActualFee());
            if (order.getTariffId() != null) {
                String rule = db.queryForList("SELECT billing_rule FROM tariff_standard WHERE tariff_id=?",
                        String.class, order.getTariffId()).stream().findFirst().orElseThrow(Charge::invalid);
                charge.verify(json, rule);
            }
        }
        db.update("""
                UPDATE send_order SET identity_result=?,inspection_result=?,actual_weight=?,actual_fee=?,order_status=?
                WHERE order_id=?
                """, identity, inspection, charge == null ? null : charge.weight(), charge == null ? null : charge.fee(),
                Integer.valueOf(0).equals(inspection) ? 4 : 0, id);
        if (charge != null) {
            ledger.notice(id, "SEND_PAYMENT_DUE", "寄件待支付",
                    "订单 " + id + " 应付运费 " + charge.fee().setScale(2).toPlainString() + " 元，请线上支付。", ledger.now());
        }
        return ledger.lock(id);
    }

    private int result(Integer value) {
        if (value == null || (value != 0 && value != 1))
            throw new BusinessException(400, INVALID_INSPECTION, "请依次完成实名核验和物品验视！");
        return value;
    }

    @Transactional
    public SendPayment pay(String id, String user) {
        var order = ledger.mine(id, user, true);
        int status = order.getOrderStatus().getValue();
        if (status == 1 || status == 2)
            return new SendPayment(id, SendPayment.OrderStatusEnum.fromValue(status), order.getPayTime(), true);
        if (status != 0)
            throw new BusinessException(409, NOT_PAYABLE, "当前订单无法支付，请刷新详情！", Map.of("orderStatus", status));
        if (order.getArrivalTime() == null || order.getIdentityResult() != SendOrder.IdentityResultEnum.NUMBER_1
                || order.getInspectionResult() != SendOrder.InspectionResultEnum.NUMBER_1
                || order.getActualWeight() == null || new BigDecimal(order.getActualWeight()).signum() <= 0
                || order.getActualFee() == null || new BigDecimal(order.getActualFee()).signum() <= 0)
            throw new BusinessException(409, NOT_PRICED, "请先完成到站核价！");
        String receipt;
        try {
            receipt = payments.createPayment(id, new BigDecimal(order.getActualFee()));
        } catch (RuntimeException failure) {
            receipt = null;
        }
        if (receipt == null || receipt.isBlank())
            throw new BusinessException(503, PAYMENT_FAILED, "支付失败，请重试或联系工作人员取消订单！");
        var now = ledger.now();
        db.update("UPDATE send_order SET order_status=1,pay_time=? WHERE order_id=?", now.toLocalDateTime(), id);
        return new SendPayment(id, SendPayment.OrderStatusEnum.NUMBER_1, now, false);
    }

    @Transactional
    public SendLabel label(String id) {
        var order = ledger.lock(id);
        switch (order.getOrderStatus().getValue()) {
            case 0 -> {
                if (order.getActualFee() == null) throw new BusinessException(409, NOT_PRICED, "请先完成到站核价！");
                throw new BusinessException(409, NOT_PAID, "请先完成支付！");
            }
            case 3 -> throw new BusinessException(409, ORDER_CANCELLED, "订单已取消，无法打印！");
            case 4 -> throw new BusinessException(409, ORDER_REJECTED, "订单已拒收，无法打印！");
        }
        String bill = order.getWaybillNo();
        if (bill == null) {
            try {
                bill = waybills.requestNumber(order.getCarrierName().getValue(), id);
            } catch (RuntimeException failure) {
                bill = null;
            }
            if (bill == null) throw new BusinessException(503, WAYBILL_FAILED, "取号失败，请按原订单重试！");
            bill = bill.strip();
            if (bill.isEmpty() || bill.codePointCount(0, bill.length()) > 64) throw invalidBill();
            try {
                db.update("UPDATE send_order SET waybill_no=? WHERE order_id=?", bill, id);
            } catch (DuplicateKeyException conflict) {
                if (conflict.getMostSpecificCause().getMessage().contains("ux_send_waybill")) throw invalidBill();
                throw conflict;
            }
        }
        return new SendLabel(order.getCarrierName(), bill, order.getSenderName(), order.getSenderMobile(),
                order.getReceiverName(), order.getReceiverMobile(), order.getReceiverAddress());
    }

    private BusinessException invalidBill() {
        return new BusinessException(409, INVALID_WAYBILL, "单号无效或已被占用，请核对运单！");
    }
}
