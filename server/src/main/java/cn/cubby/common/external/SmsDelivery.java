package cn.cubby.common.external;

import java.util.concurrent.*;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class SmsDelivery {
    private final SmsService service;
    private final int timeout;

    public SmsDelivery(SmsService service, @Value("${cubby.mock.sms-timeout-ms}") int timeout) {
        this.service = service;
        this.timeout = timeout;
    }

    public boolean send(String mobile, String message) {
        var call = new FutureTask<>(() -> service.send(mobile, message));
        Thread.startVirtualThread(call);
        try {
            if (call.get(timeout, TimeUnit.MILLISECONDS)) return true;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (ExecutionException | TimeoutException ignored) {
            // 同返回 false 一样记录一次失败，不重试，不输出号码和短信内容。
        } finally {
            call.cancel(true);
        }
        LoggerFactory.getLogger(SmsDelivery.class).warn("短信发送失败或超时");
        return false;
    }
}
