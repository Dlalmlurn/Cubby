package cn.cubby.common;

import java.time.Clock;
import java.time.Instant;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final Clock clock;

    public HealthController(Clock clock) {
        this.clock = clock;
    }

    public record Health(String status, Instant time) {}

    @GetMapping("/api/health")
    public Health health() {
        return new Health("UP", clock.instant());
    }
}
