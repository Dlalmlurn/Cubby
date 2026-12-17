package cn.cubby.account;

import cn.cubby.common.BusinessException;
import cn.cubby.common.external.SmsDelivery;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Locale;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import static cn.cubby.common.ErrorCode.*;

@Service
class VerificationCodes {
    private final SecureRandom random = new SecureRandom();
    private final Clock clock;
    private final BCryptPasswordEncoder encoder;
    private final JdbcTemplate db;
    private final SmsDelivery sms;
    private final boolean dev;
    private final int interval;
    private final int minutes;
    private final int limit;

    VerificationCodes(Clock clock, BCryptPasswordEncoder encoder, JdbcTemplate db, SmsDelivery sms, Environment env,
            @Value("${cubby.auth.code-interval-seconds}") int interval, @Value("${cubby.auth.code-minutes}") int minutes,
            @Value("${cubby.auth.code-max-attempts}") int limit) {
        this.clock = clock;
        this.encoder = encoder;
        this.db = db;
        this.sms = sms;
        this.dev = env.matchesProfiles("dev");
        this.interval = interval;
        this.minutes = minutes;
        this.limit = limit;
    }

    static String normalize(String input) {
        var mobile = input == null ? "" : input.strip().replaceFirst("^\\+86", "");
        if (!mobile.matches("1[3-9][0-9]{9}")) throw new BusinessException(400, MOBILE_INVALID, "请核对手机号！");
        return mobile;
    }

    @Transactional
    public OffsetDateTime send(String input, String purpose, String userId) {
        String mobile = normalize(input);
        if ("REBIND".equals(purpose)) {
            if (userId == null) throw new BusinessException(401, ORIGINAL_LOGIN_REQUIRED, "请先登录原账户！");
        } else if (!"REGISTER".equals(purpose) && !"LOGIN".equals(purpose)) {
            throw new BusinessException(400, INVALID_INPUT, "请核对操作和输入条件！");
        }
        // 号码尚无验证码行时也需要锁。不同用途共用事务级锁，提交后才允许下一次发送。
        db.queryForList("SELECT pg_advisory_xact_lock(?)", Long.parseLong(mobile));
        var last = db.queryForObject("SELECT max(sent_time) FROM verification_code WHERE mobile=?",
                LocalDateTime.class, mobile);
        if (last != null && LocalDateTime.now(clock).isBefore(last.plusSeconds(interval))) {
            throw new BusinessException(429, CODE_TOO_FREQUENT, "发送过于频繁，请满 " + interval + " 秒后再试！");
        }
        String code = String.format(Locale.ROOT, "%06d", random.nextInt(1_000_000));
        if (!sms.send(mobile, code)) throw new BusinessException(500, CODE_SEND_FAILED, "验证码发送失败，请重试！");
        var sent = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        var expires = sent.plusMinutes(minutes);
        db.update("""
                INSERT INTO verification_code(mobile,purpose,code_hash,original_user_id,sent_time,expire_time)
                VALUES (?,?,?,?,?,?) ON CONFLICT (mobile,purpose) DO UPDATE SET
                  code_hash=excluded.code_hash, original_user_id=excluded.original_user_id,
                  sent_time=excluded.sent_time, expire_time=excluded.expire_time, failed_attempts=0, consumed_time=NULL
                """, mobile, purpose, encoder.encode(code), userId, sent, expires);
        if (dev) TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCommit() {
                LoggerFactory.getLogger(VerificationCodes.class).info("本机模拟短信验证码 {}", code);
            }
        });
        return expires.atZone(clock.getZone()).toOffsetDateTime();
    }

    // 验码先独立提交，错误计数和消费都不能被后续业务回滚。
    @Transactional(propagation = Propagation.REQUIRES_NEW, noRollbackFor = BusinessException.class)
    public void consume(String mobile, String purpose, String code, String originalUser) {
        var rows = db.queryForList("SELECT * FROM verification_code WHERE mobile=? AND purpose=? FOR UPDATE",
                mobile, purpose);
        var now = LocalDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (rows.isEmpty()) throw invalid();
        var row = rows.getFirst();
        if (!java.util.Objects.equals(originalUser, row.get("original_user_id"))) throw invalid();
        if (row.get("consumed_time") != null || now.isBefore(((java.sql.Timestamp) row.get("sent_time")).toLocalDateTime())
                || !now.isBefore(((java.sql.Timestamp) row.get("expire_time")).toLocalDateTime())) throw invalid();
        int attempts = ((Number) row.get("failed_attempts")).intValue();
        if (attempts >= limit) throw exhausted();
        if (code == null || !code.matches("[0-9]{6}") || !encoder.matches(code, (String) row.get("code_hash"))) {
            db.update("UPDATE verification_code SET failed_attempts=failed_attempts+1 WHERE mobile=? AND purpose=?",
                    mobile, purpose);
            throw attempts + 1 >= limit ? exhausted() : invalid();
        }
        db.update("UPDATE verification_code SET consumed_time=? WHERE mobile=? AND purpose=?", now, mobile, purpose);
    }

    private BusinessException invalid() { return new BusinessException(400, CODE_INVALID, "验证码无效或已过期，请重新获取！"); }
    private BusinessException exhausted() { return new BusinessException(400, CODE_LIMIT, "验证码错误次数过多，请重新获取！"); }
}
