package cn.cubby.account;

import cn.cubby.api.JApi;
import cn.cubby.inbound.ParcelLedger;
import cn.cubby.api.model.*;
import cn.cubby.common.AllowedRoles;
import cn.cubby.common.BusinessException;
import jakarta.annotation.security.PermitAll;
import java.time.Clock;
import java.time.OffsetDateTime;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import static cn.cubby.common.AllowedRoles.Role.*;
import static cn.cubby.common.ErrorCode.*;

@RestController
@RequestMapping("/api")
public class AccountController implements JApi {
    private final JdbcTemplate db;
    private final Clock clock;
    private final BCryptPasswordEncoder passwords;
    private final TransactionTemplate transactions;
    private final LoginSessions sessions;
    private final VerificationCodes codes;
    private final PickupNotices notices;
    private final ParcelLedger ledger;
    private final String station;
    private final IdentityCodes identity;

    AccountController(JdbcTemplate db, Clock clock, BCryptPasswordEncoder passwords, TransactionTemplate transactions,
            LoginSessions sessions, VerificationCodes codes, PickupNotices notices, ParcelLedger ledger,
            @Value("${cubby.station.name}") String station, IdentityCodes identity) {
        this.identity = identity;
        this.db = db;
        this.clock = clock;
        this.passwords = passwords;
        this.transactions = transactions;
        this.sessions = sessions;
        this.codes = codes;
        this.notices = notices;
        this.ledger = ledger;
        this.station = station;
    }

    @Override
    @PermitAll
    public ResponseEntity<Health> healthGet() {
        return ResponseEntity.ok(new Health().status("UP").time(OffsetDateTime.now(clock)));
    }

    @Override
    @AllowedRoles({USER, OPERATOR})
    public ResponseEntity<StationGet200Response> stationGet() {
        return ResponseEntity.ok(new StationGet200Response(station));
    }

    @Override
    @PermitAll
    public ResponseEntity<OperatorSessionsPost200Response> operatorSessionsPost(OperatorSessionsPostRequest request) {
        String workstation = request.getWorkstationId();
        if (workstation == null || workstation.isBlank() || !workstation.equals(workstation.strip())
                || workstation.length() > 64) throw new BusinessException(400, INVALID_INPUT, "请核对操作和输入条件！");
        String id = request.getOperId();
        record Duty(OperatorProfile profile, LoginSessions.Ticket ticket) {}
        var duty = transactions.execute(status -> {
            var rows = db.queryForList("""
                    SELECT oper_name,password_hash FROM operator JOIN operator_credential USING(oper_id)
                    WHERE oper_id=? AND disabled_time IS NULL FOR UPDATE OF operator_credential
                    """, id);
            if (rows.isEmpty() || !matches(request.getCredential(), rows.getFirst().get("password_hash")))
                throw new BusinessException(401, OPERATOR_AUTH_FAILED, "人员认证失败，请重新认证！");
            var profile = new OperatorProfile(id, (String) rows.getFirst().get("oper_name"));
            return new Duty(profile, sessions.create(OPERATOR, id, workstation));
        });
        return ResponseEntity.ok(new OperatorSessionsPost200Response(duty.profile(), sessions.sign(duty.ticket()))
                .expiresAt(duty.ticket().expires()));
    }

    @Override
    @AllowedRoles(USER)
    public ResponseEntity<MeIdentityCodePost200Response> meIdentityCodePost() {
        return ResponseEntity.ok(identity.issue(SecurityContextHolder.getContext().getAuthentication().getName()));
    }

    @Override
    @AllowedRoles(OPERATOR)
    public ResponseEntity<DevicesDeviceIdDisablePost200Response> devicesDeviceIdDisablePost(String deviceId) {
        var disabled = transactions.execute(status -> {
            var now = OffsetDateTime.now(clock).withNano(0);
            var rows = db.query("""
                    UPDATE device_credential SET disabled_time=coalesce(disabled_time,?)
                    WHERE device_id=? RETURNING disabled_time
                    """, (rs, n) -> rs.getTimestamp(1).toLocalDateTime().atZone(clock.getZone()).toOffsetDateTime(),
                    now.toLocalDateTime(), deviceId);
            if (rows.isEmpty()) throw new BusinessException(404, DEVICE_NOT_FOUND, "未找到设备，请核对设备编号！");
            db.update("UPDATE auth_session SET revoked_time=? WHERE device_id=? AND revoked_time IS NULL",
                    now.toLocalDateTime(), deviceId);
            return rows.getFirst();
        });
        return ResponseEntity.ok(new DevicesDeviceIdDisablePost200Response(deviceId, disabled));
    }

    private boolean matches(String credential, Object hash) {
        return credential != null && !credential.isBlank() && credential.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= 72
                && passwords.matches(credential, (String) hash);
    }

    @Override
    @PermitAll
    public ResponseEntity<DeviceSessionsPost200Response> deviceSessionsPost(DeviceSessionsPostRequest request) {
        var ticket = transactions.execute(status -> {
            var hashes = db.queryForList("""
                    SELECT secret_hash FROM device_credential WHERE device_id=? AND disabled_time IS NULL FOR UPDATE
                    """, String.class, request.getDeviceId());
            if (hashes.isEmpty() || !matches(request.getCredential(), hashes.getFirst()))
                throw new BusinessException(401, DEVICE_AUTH_FAILED, "请重新认证终端！");
            return sessions.create(DEVICE, request.getDeviceId(), null);
        });
        return ResponseEntity.ok(new DeviceSessionsPost200Response(sessions.sign(ticket), ticket.expires()));
    }

    @Override
    @PermitAll
    public ResponseEntity<VerificationCodesPost200Response> verificationCodesPost(VerificationCodesPostRequest request) {
        String userId = null;
        if ("REBIND".equals(request.getPurpose())) {
            var auth = SecurityContextHolder.getContext().getAuthentication();
            if (!(auth instanceof org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken))
                throw new BusinessException(401, ORIGINAL_LOGIN_REQUIRED, "请先登录原账户！");
            if (auth.getAuthorities().stream().noneMatch(a -> a.getAuthority().equals("ROLE_USER")))
                throw new BusinessException(403, FORBIDDEN, "无操作权限");
            userId = auth.getName();
        }
        return ResponseEntity.ok(new VerificationCodesPost200Response(
                codes.send(request.getMobile(), request.getPurpose(), userId)));
    }

    @Override
    @PermitAll
    public ResponseEntity<AccountSession> accountsPost(AccountsPostRequest request) {
        String name = request.getUserName() == null ? "" : request.getUserName().strip();
        if (name.codePointCount(0, name.length()) > 50)
            throw new BusinessException(400, USER_NAME_INVALID, "姓名不能超过 50 个字符！");
        return ResponseEntity.status(201).body(student(request.getMobile(), request.getCode(), true,
                name.isEmpty() ? null : name));
    }

    @Override
    @PermitAll
    public ResponseEntity<AccountSession> sessionsPost(SessionsPostRequest request) {
        return ResponseEntity.ok(student(request.getMobile(), request.getCode(), false, null));
    }

    @Override
    @AllowedRoles(USER)
    public ResponseEntity<MeParcelsGet200Response> meParcelsGet(Integer page, Integer pageSize, String status) {
        String id = SecurityContextHolder.getContext().getAuthentication().getName();
        return ResponseEntity.ok(ledger.mine(id, page, pageSize, status));
    }

    private AccountSession student(String input, String code, boolean register, String name) {
        String mobile = VerificationCodes.normalize(input);
        codes.consume(mobile, register ? "REGISTER" : "LOGIN", code);
        record Login(AccountSession response, LoginSessions.Ticket ticket) {}
        var result = transactions.execute(status -> {
            if (register && db.update("INSERT INTO user_account(mobile,user_name) VALUES (?,?) ON CONFLICT (mobile) DO NOTHING",
                    mobile, name) == 0) throw new BusinessException(409, MOBILE_TAKEN, "该手机号已被占用！");
            var accounts = db.query("SELECT user_id,user_name FROM user_account WHERE mobile=? FOR UPDATE",
                    (rs, n) -> new Account().userId(rs.getString(1)).userName(rs.getString(2)).mobile(mobile), mobile);
            if (accounts.isEmpty()) throw new BusinessException(404, ACCOUNT_NOT_FOUND, "该手机号尚未注册，请先注册！");
            var account = accounts.getFirst();
            String id = account.getUserId();
            var response = new AccountSession(account).linkedCount(notices.link(mobile, id))
                    .noticeCount(notices.backfill(id));
            return new Login(response, sessions.create(USER, id, null));
        });
        return result.response().accessToken(sessions.sign(result.ticket())).expiresAt(result.ticket().expires());
    }
}
