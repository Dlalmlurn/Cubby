package cn.cubby.common;

import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "cubby.schedule.enabled", havingValue = "true")
public class JobSchedule {
    public record RetentionScan() {}
    public record OrderTimeoutScan() {}

    private final ApplicationEventPublisher events;

    public JobSchedule(ApplicationEventPublisher events) {
        this.events = events;
    }

    @Scheduled(fixedDelayString = "${cubby.retention.scan-minutes}", timeUnit = TimeUnit.MINUTES)
    void retention() { events.publishEvent(new RetentionScan()); }

    @Scheduled(fixedDelayString = "${cubby.send.timeout-scan-seconds}", timeUnit = TimeUnit.SECONDS)
    void timeout() { events.publishEvent(new OrderTimeoutScan()); }
}
