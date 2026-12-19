package cn.cubby.returns;

import cn.cubby.exception.ParcelFlow;
import java.time.LocalDateTime;
import org.springframework.stereotype.Service;

/**
 * F02 在结案事务内调用 I02 登记退回。与扫码办理分开成独立 Bean，测试可单独替换本接口。
 */
@Service
class ReturnFlow implements ParcelFlow.Returns {
    private final ReturnService returns;

    ReturnFlow(ReturnService returns) {
        this.returns = returns;
    }

    @Override
    public void handover(String parcelId, String operator, int reason, String carrier, LocalDateTime time) {
        returns.handover(parcelId, operator, reason, carrier, time);
    }
}
