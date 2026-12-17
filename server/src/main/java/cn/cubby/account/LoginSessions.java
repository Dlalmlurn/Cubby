package cn.cubby.account;

import cn.cubby.common.AllowedRoles.Role;
import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class LoginSessions implements OAuth2TokenValidator<Jwt> {
    record Ticket(UUID sid, Role role, String id, OffsetDateTime issued, OffsetDateTime expires) {}

    private final JdbcTemplate db;
    private final Clock clock;
    private final JwtEncoder encoder;
    private final int hours;

    LoginSessions(JdbcTemplate db, Clock clock, JwtEncoder encoder, @Value("${cubby.auth.session-hours}") int hours) {
        this.db = db;
        this.clock = clock;
        this.encoder = encoder;
        this.hours = hours;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Ticket create(Role role, String id, String workstation) {
        var now = OffsetDateTime.now(clock).truncatedTo(ChronoUnit.SECONDS);
        if (role == Role.OPERATOR) {
            db.update("UPDATE auth_session SET revoked_time=? WHERE workstation_id=? AND revoked_time IS NULL",
                    now.toLocalDateTime(), workstation);
        }
        var ticket = new Ticket(UUID.randomUUID(), role, id, now, now.plusHours(hours));
        db.update("""
                INSERT INTO auth_session(session_id, subject_type, user_id, oper_id, device_id, workstation_id,
                    issued_time, expire_time) VALUES (?,?,?,?,?,?,?,?)
                """, ticket.sid(), role.name(), role == Role.USER ? id : null, role == Role.OPERATOR ? id : null,
                role == Role.DEVICE ? id : null, workstation, now.toLocalDateTime(), ticket.expires().toLocalDateTime());
        return ticket;
    }

    String sign(Ticket ticket) {
        var claims = JwtClaimsSet.builder().subject(ticket.id()).issuedAt(ticket.issued().toInstant())
                .expiresAt(ticket.expires().toInstant()).claim("purpose", "LOGIN")
                .claim("role", ticket.role().name()).claim("sid", ticket.sid().toString()).build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        var invalid = OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token"));
        var now = clock.instant();
        if (!"LOGIN".equals(jwt.getClaimAsString("purpose")) || jwt.getIssuedAt() == null
                || jwt.getExpiresAt() == null || now.isBefore(jwt.getIssuedAt()) || !now.isBefore(jwt.getExpiresAt())
                || jwt.getClaimAsString("sid") == null) return invalid;
        UUID sid;
        try {
            sid = UUID.fromString(jwt.getClaimAsString("sid"));
        } catch (IllegalArgumentException ex) {
            return invalid;
        }
        boolean valid = Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS (
                    SELECT 1 FROM auth_session s
                    LEFT JOIN user_account u ON u.user_id=s.user_id
                    LEFT JOIN operator_credential o ON o.oper_id=s.oper_id AND o.disabled_time IS NULL
                    LEFT JOIN device_credential d ON d.device_id=s.device_id AND d.disabled_time IS NULL
                    WHERE s.session_id=? AND s.subject_type=? AND s.revoked_time IS NULL
                      AND coalesce(u.user_id, o.oper_id, d.device_id)=?
                      AND s.issued_time=? AND s.expire_time=?
                )
                """, Boolean.class, sid, jwt.getClaimAsString("role"), jwt.getSubject(),
                LocalDateTime.ofInstant(jwt.getIssuedAt(), clock.getZone()),
                LocalDateTime.ofInstant(jwt.getExpiresAt(), clock.getZone())));
        return valid ? OAuth2TokenValidatorResult.success() : invalid;
    }
}
