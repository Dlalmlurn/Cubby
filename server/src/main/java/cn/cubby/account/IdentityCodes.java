package cn.cubby.account;

import cn.cubby.api.model.MeIdentityCodePost200Response;
import cn.cubby.common.BusinessException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.SecretKey;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import static cn.cubby.common.ErrorCode.*;

@Service
public class IdentityCodes {
    private static final int TAG_BYTES = 16;
    private final SecretKey key;
    private final Clock clock;
    private final JdbcTemplate db;
    private final int seconds;

    IdentityCodes(SecretKey key, Clock clock, JdbcTemplate db, @Value("${cubby.auth.identity-seconds}") int seconds) {
        this.key = key;
        this.clock = clock;
        this.db = db;
        this.seconds = seconds;
    }

    // 用途前缀参与签名，避免与登录 JWT 混用。压缩常规 UUID 使条形码能在手机上完整显示。
    private byte[] signature(byte[] data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(key);
            mac.update("Cubby:PICKUP:v1:".getBytes(StandardCharsets.US_ASCII));
            return Arrays.copyOf(mac.doFinal(data), TAG_BYTES);
        } catch (GeneralSecurityException ex) {
            throw new BusinessException(500, SIGN_FAILED, "身份码获取失败，请刷新！");
        }
    }

    MeIdentityCodePost200Response issue(String userId) {
        var issued = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        var expires = issued.plusSeconds(seconds);
        boolean uuid = userId.matches("[0-9a-f]{32}");
        byte[] id = uuid ? HexFormat.of().parseHex(userId) : userId.getBytes(StandardCharsets.UTF_8);
        byte[] payload = ByteBuffer.allocate(9 + id.length).put((byte) (uuid ? 1 : 0))
                .putInt((int) issued.toEpochSecond()).putInt((int) expires.toEpochSecond()).put(id).array();
        byte[] bytes = ByteBuffer.allocate(payload.length + TAG_BYTES).put(payload).put(signature(payload)).array();
        return new MeIdentityCodePost200Response(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes), issued, expires);
    }

    /** B01 在最终提交时调用，返回实际取件账户。签发至失效之间允许同一人连续取件。 */
    public String verify(String code) {
        if (code == null || code.length() > 256) throw invalid();
        byte[] bytes;
        try {
            bytes = Base64.getUrlDecoder().decode(code);
        } catch (IllegalArgumentException ex) {
            throw invalid();
        }
        int end = bytes.length - TAG_BYTES;
        if (end <= 9 || !Base64.getUrlEncoder().withoutPadding().encodeToString(bytes).equals(code)
                || !MessageDigest.isEqual(signature(Arrays.copyOf(bytes, end)), Arrays.copyOfRange(bytes, end, bytes.length)))
            throw invalid();
        var data = ByteBuffer.wrap(bytes);
        boolean uuid = data.get() == 1;
        long from = Integer.toUnsignedLong(data.getInt());
        long until = Integer.toUnsignedLong(data.getInt());
        long now = clock.instant().getEpochSecond();
        if (now < from || now >= until) throw invalid();
        String id = uuid ? HexFormat.of().formatHex(bytes, 9, end)
                : new String(bytes, 9, end - 9, StandardCharsets.UTF_8);
        if (db.queryForList("SELECT user_id FROM user_account WHERE user_id=?", id).isEmpty()) throw invalid();
        return id;
    }

    private static BusinessException invalid() {
        return new BusinessException(400, INVALID_IDENTITY_CODE, "身份信息识别失败，请重新出示身份码！");
    }
}
