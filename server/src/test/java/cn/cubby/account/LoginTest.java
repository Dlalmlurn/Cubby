package cn.cubby.account;

import cn.cubby.AcceptanceTest;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class LoginTest extends AcceptanceTest {
    @Test
    @DisplayName("工作人员登录、口令错误保留原会话、重新上岗吊销旧会话")
    void operatorSession() throws Exception {
        String token = operator();
        var wrong = submit("operator-sessions", Map.of("operId", "OP01", "credential", "wrong",
                "workstationId", "W1"), null, 401);
        assertThat(wrong.path("code").asText()).isEqualTo("OPERATOR_AUTH_FAILED");
        request(get("/api/station"), token, 200);
        String next = operator();
        request(get("/api/station"), token, 401);
        request(post("/api/me/identity-code"), next, 403);
        request(get("/api/station"), next, 200);
        advance(12 * 3600);
        request(get("/api/station"), next, 401);
        request(get("/api/station"), "malformed", 401);
        request(get("/api/station"), null, 401);
        request(post("/api/sessions").contentType("application/json").content("{"), null, 400);
    }

    @Test
    void credentialsAndRoles() throws Exception {
        var body = Map.of("deviceId", "KIOSK-01", "credential", "device-test");
        String device = submit("device-sessions", body, null, 200).path("accessToken").asText();
        request(get("/api/accounts"), device, 403);
        db.update("UPDATE device_credential SET disabled_time=now()");
        request(get("/api/accounts"), device, 401);
        submit("device-sessions", body, null, 401);
        String student = register("13800000003");
        request(get("/api/station"), student, 200);
        request(get("/api/accounts"), student, 403);
        String staff = operator();
        db.update("UPDATE operator_credential SET disabled_time=now()");
        request(get("/api/station"), staff, 401);
    }

    @Test
    @DisplayName("TC-J01-01 验证码用途、有效期边界和单次注册")
    void registration() throws Exception {
        var mobile = "13800000001";
        var input = Map.of("mobile", mobile, "purpose", "REGISTER");
        submit("verification-codes", Map.of("mobile", "12800000001", "purpose", "REGISTER"), null, 400);
        assertThat(lastSms.get()).isNull();
        var sent = submit("verification-codes", Map.of("mobile", " +86" + mobile + " ", "purpose", "REGISTER"), null, 200);
        assertThat(sent.path("expiresAt").asText()).isEqualTo("2026-06-01T10:05:00+08:00");
        assertThat(lastSms.get()).matches("[0-9]{6}");
        var first = Map.of("mobile", mobile, "code", lastSms.get());
        submit("sessions", first, null, 400);
        advance(300);
        submit("accounts", first, null, 400);
        submit("verification-codes", input, null, 200);
        var old = lastSms.get();
        advance(360);
        var current = Map.of("mobile", mobile, "code", code(mobile, "REGISTER"));
        if (!old.equals(current.get("code"))) submit("accounts", Map.of("mobile",mobile,"code",old), null, 400);
        var account = submit("accounts", current, null, 201).get("account");
        assertThat(account.path("userName").isNull()).isTrue();
        assertThat(account.path("mobile").asText()).isEqualTo(mobile);
        submit("accounts", current, null, 400);
        advance(420);
        assertThat(submit("sessions", Map.of("mobile", mobile, "code", code(mobile, "LOGIN")), null, 200)
                .get("account")).isEqualTo(account);
    }

    @Test
    @DisplayName("TC-J01-05 跨用途限速、错误次数、并发消费及短信失败")
    void limits() throws Exception {
        String mobile = "13800000006";
        db.update("INSERT INTO user_account(mobile) VALUES (?)", mobile);
        var input = Map.of("mobile",mobile, "purpose","LOGIN");
        assertThat(race("verification-codes", input)).containsExactlyInAnyOrder(200,429);
        advance(59);
        submit("verification-codes", Map.of("mobile", mobile, "purpose","REGISTER"), null, 429);
        var first = lastSms.get();
        var wrong = "000000".equals(first) ? "111111" : "000000";
        for (int i=1; i<=6; i++) {
            var result = submit("sessions", Map.of("mobile",mobile,"code",i == 6 ? first : wrong), null, 400);
            assertThat(result.path("code").asText()).isEqualTo(i >= 5 ? "CODE_LIMIT" : "CODE_INVALID");
        }
        assertThat(db.queryForObject("SELECT failed_attempts FROM verification_code", Integer.class)).isEqualTo(5);
        advance(60);
        var login = Map.of("mobile",mobile,"code",code(mobile,"LOGIN"));
        assertThat(race("sessions", login)).containsExactlyInAnyOrder(200,400);
        assertThat(db.queryForObject("SELECT consumed_time IS NOT NULL FROM verification_code", Boolean.class)).isTrue();
        advance(120);
        var second = code(mobile, "LOGIN");
        advance(180);
        when(sms.send(anyString(), anyString())).thenReturn(false);
        assertThat(submit("verification-codes", input, null, 500).path("code").asText()).isEqualTo("CODE_SEND_FAILED");
        submit("sessions", Map.of("mobile", mobile, "code",second), null, 200);
    }

    private List<Integer> race(String path, Object body) throws Exception {
        var gate = new CyclicBarrier(2);
        Callable<Integer> call = () -> {
            gate.await(5, TimeUnit.SECONDS);
            return mvc.perform(post("/api/" + path).contentType("application/json")
                    .content(json.writeValueAsBytes(body))).andReturn().getResponse().getStatus();
        };
        try (var pool = Executors.newFixedThreadPool(2)) {
            var results = pool.invokeAll(List.of(call, call));
            return List.of(results.getFirst().get(), results.getLast().get());
        }
    }
}
