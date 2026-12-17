package cn.cubby.common.external;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MockServices {
    @Bean
    SmsService mockSms(@Value("${cubby.mock.sms-fail:false}") boolean fail) {
        return (mobile, message) -> !fail;
    }

    @Bean
    PaymentService mockPayment() {
        return (orderId, amount) -> "mock-payment-" + orderId;
    }

    @Bean
    WaybillService mockWaybill() {
        return (carrier, orderId) -> "MOCK-" + orderId;
    }

    @Bean
    TrackingService mockTracking() {
        return (carrier, waybillNo) -> List.of();
    }
}
