package cn.cubby.account;

import cn.cubby.AcceptanceTest;
import cn.cubby.common.BusinessException;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static cn.cubby.common.ErrorCode.INVALID_IDENTITY_CODE;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;

class IdentityTest extends AcceptanceTest {
    @Autowired IdentityCodes codes;

    @Test
    @DisplayName("TC-J02-01 取件身份码的签名、用途及提交时刻边界")
    void expiry() throws Exception {
        String student = register("13800000001");
        String id = db.queryForObject("SELECT user_id FROM user_account", String.class);
        var result = request(post("/api/me/identity-code"), student, 200);
        assertThat(result.path("issuedAt").asText()).isEqualTo("2026-06-01T10:00:00+08:00");
        assertThat(result.path("expiresAt").asText()).isEqualTo("2026-06-01T10:01:00+08:00");
        String first = result.path("identityCode").asText();
        reject(student);
        reject("B" + first.substring(1));
        advance(-1);
        reject(first);
        advance(59);
        assertThat(codes.verify(first)).isEqualTo(id);
        advance(60);
        reject(first);
        String next = request(post("/api/me/identity-code"), student, 200).path("identityCode").asText();
        assertThat(codes.verify(next)).isEqualTo(id);
        request(get("/api/me/notices"), next, 401);
        db.update("DELETE FROM auth_session");
        db.update("DELETE FROM user_account");
        reject(next);
    }

    private void reject(String code) {
        assertThatThrownBy(() -> codes.verify(code)).isInstanceOfSatisfying(BusinessException.class,
                ex -> assertThat(ex.code()).isEqualTo(INVALID_IDENTITY_CODE));
    }

    @Test
    @DisplayName("TC-J02-02 三端权限、停用设备吊销已有会话、会话到期")
    void disable() throws Exception {
        var body = Map.of("deviceId","KIOSK-01","credential","device-test");
        String device = submit("device-sessions", body, null, 200).path("accessToken").asText();
        String student = register("13800000002");
        String staff = operator();
        var path = "/api/devices/KIOSK-01/disable";
        request(get("/api/accounts"), device, 403);
        request(post(path), student, 403);
        request(post(path), device, 403);
        request(post("/api/me/identity-code"), staff, 403);
        request(post("/api/me/identity-code"), device, 403);
        request(post("/api/devices/unknown/disable"), staff, 404);
        var result = request(post(path), staff, 200);
        assertThat(db.queryForObject("SELECT count(*) FROM auth_session WHERE device_id='KIOSK-01' AND revoked_time IS NOT NULL",
                Integer.class)).isOne();
        request(get("/api/accounts"), device, 401);
        submit("device-sessions", body, null, 401);
        advance(10);
        assertThat(request(post(path), staff, 200)).isEqualTo(result);
        advance(43200);
        request(get("/api/station"), staff, 401);
    }
}
