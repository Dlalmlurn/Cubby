package cn.cubby.common.external;

import java.math.BigDecimal;

public interface PaymentService {
    String createPayment(String orderId, BigDecimal amount);
}
