package cn.cubby.common;

import cn.cubby.AcceptanceTest;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.web.bind.annotation.*;

import static cn.cubby.common.AllowedRoles.Role.*;
import static cn.cubby.common.ErrorCode.SEND_FORBIDDEN;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class ControllerAccessTest extends AcceptanceTest {
    @TestConfiguration(proxyBeanMethods = false)
    @RestController
    @RequestMapping("/api/role-test")
    static class ExampleController {
        @PostMapping("/payment")
        @AllowedRoles(value = USER, deniedCode = SEND_FORBIDDEN, deniedMessage = "当前账户无权办理寄件业务！")
        Map<String, String> payment() {
            return Map.of("result", "ok");
        }

        @GetMapping("/undeclared")
        Map<String, String> undeclared() {
            return Map.of("result", "ok");
        }
    }

    @Test
    @DisplayName("TC-E02-01 Bug #23 学生可访问支付方法，角色错误按方法返回，未声明权限默认拒绝")
    void authorizeByControllerMethod() throws Exception {
        var path = "/api/role-test/payment";
        assertThat(request(post(path), null, 401).path("code").asText()).isEqualTo("UNAUTHORIZED");
        String staff = operator();
        String student = register("13800000005");
        assertThat(request(post(path), student, 200).path("result").asText()).isEqualTo("ok");
        var error = request(post(path), staff, 403);
        assertThat(error.path("code").asText()).isEqualTo("SEND_FORBIDDEN");
        assertThat(error.path("message").asText()).isEqualTo("当前账户无权办理寄件业务！");
        request(get("/api/role-test/undeclared"), staff, 403);
        request(get("/api/station"), student, 200);
        request(get("/api/station"), staff, 200);
        assertThat(request(get("/api/parcels"), student, 403).path("code").asText()).isEqualTo("STAFF_ONLY");
    }
}
