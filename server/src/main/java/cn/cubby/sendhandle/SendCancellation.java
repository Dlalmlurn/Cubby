package cn.cubby.sendhandle;

import cn.cubby.api.model.SendCancel;
import cn.cubby.api.model.SendOrder;
import cn.cubby.common.BusinessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import static cn.cubby.common.ErrorCode.*;

@Service
public class SendCancellation {
    private final SendLedger ledger;
    private final JdbcTemplate db;

    SendCancellation(SendLedger ledger, JdbcTemplate db) {
        this.ledger = ledger;
        this.db = db;
    }

    @Transactional
    public SendCancel onsite(String id) {
        var order = ledger.lock(id);
        if (order.getArrivalTime() == null) throw new BusinessException(409, ONSITE_ONLY, "仅可现场取消已到站订单！");
        return cancel(order);
    }

    /** H01 本人入口传入会话中的用户编号，与柜台取消共用订单行锁及状态判断。 */
    @Transactional
    public SendCancel bySender(String id, String userId) {
        return cancel(ledger.mine(id, userId, true));
    }

    private SendCancel cancel(SendOrder order) {
        String id = order.getOrderId();
        int status = order.getOrderStatus().getValue();
        switch (status) {
            case 1 -> throw new BusinessException(409, PAID_OFFLINE, "请联系工作人员线下处理");
            case 2 -> throw new BusinessException(409, ALREADY_COLLECTED, "订单已揽收，无法取消！");
            case 4 -> throw new BusinessException(409, ALREADY_REJECTED, "订单已拒收，无需取消！");
            case 0 -> db.update("UPDATE send_order SET order_status=3,cancel_reason=0 WHERE order_id=?", id);
        }
        return new SendCancel(id, SendCancel.OrderStatusEnum.NUMBER_3, status == 3
                ? SendCancel.CancelReasonEnum.fromValue(order.getCancelReason().getValue())
                : SendCancel.CancelReasonEnum.NUMBER_0, status == 3);
    }
}
