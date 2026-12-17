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
    PaymentService mockPayment(@Value("${cubby.mock.payment-fail:false}") boolean fail) {
        return (orderId, amount) -> fail ? null : "mock-payment-" + orderId;
    }

    @Bean
    WaybillService mockWaybill(@Value("${cubby.mock.waybill-fail:false}") boolean fail) {
        return (carrier, orderId) -> fail ? null : "MOCK-" + orderId;
    }

    @Bean
    TrackingService mockTracking(@Value("${cubby.mock.tracking-fail:false}") boolean fail) {
        return (carrier, waybillNo) -> {
            if (fail) throw new IllegalStateException("模拟物流查询失败");
            return List.of();
        };
    }
}
