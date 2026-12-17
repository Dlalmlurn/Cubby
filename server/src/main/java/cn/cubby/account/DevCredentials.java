package cn.cubby.account;

import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

@Configuration
@Profile("dev")
class DevCredentials {
    @Bean
    ApplicationRunner initializeCredentials(JdbcTemplate db, BCryptPasswordEncoder passwords,
            @Value("${cubby.dev.oper-id}") String operator, @Value("${cubby.dev.oper-password}") String password,
            @Value("${cubby.dev.device-id}") String device, @Value("${cubby.dev.device-secret}") String secret) {
        return args -> {
            var log = LoggerFactory.getLogger(DevCredentials.class);
            if (db.queryForList("SELECT oper_id FROM operator_credential WHERE oper_id=?", operator).isEmpty()) {
                if (password.isBlank()) log.warn("请设置 CUBBY_DEV_OPER_PASSWORD");
                else if (db.update("""
                        INSERT INTO operator_credential(oper_id, password_hash)
                        SELECT oper_id, ? FROM operator WHERE oper_id=? ON CONFLICT DO NOTHING
                        """, passwords.encode(password), operator) == 0) log.warn("未找到初始工作人员档案");
            }
            if (db.queryForList("SELECT device_id FROM device_credential WHERE device_id=?", device).isEmpty()) {
                if (secret.isBlank()) log.warn("请设置 CUBBY_DEV_DEVICE_SECRET");
                else db.update("INSERT INTO device_credential(device_id,secret_hash) VALUES (?,?) ON CONFLICT DO NOTHING",
                        device, passwords.encode(secret));
            }
        };
    }
}
