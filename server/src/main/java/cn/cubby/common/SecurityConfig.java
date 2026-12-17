package cn.cubby.common;

import cn.cubby.account.LoginSessions;
import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.List;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.AccessDeniedHandler;

@Configuration
@EnableMethodSecurity
class SecurityConfig {
    @Bean
    SecurityFilterChain security(HttpSecurity http, ApiErrors errors) throws Exception {
        AuthenticationEntryPoint login = (req, res, ex) ->
                errors.write(res, 401, ErrorCode.UNAUTHORIZED, "请重新登录！");
        AccessDeniedHandler denied = (req, res, ex) -> {
            if (req.getRequestURI().matches("/api/(inbound-photos|parcels(/pickup-suffix|/[^/]+/(label|shelving|inbound-photos/[^/]+))?)")) {
                errors.write(res, 403, ErrorCode.STAFF_ONLY, "当前账户无权办理到件业务！");
            } else errors.write(res, 403, ErrorCode.FORBIDDEN, "无操作权限");
        };
        return http.csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(a -> a
                        .requestMatchers(HttpMethod.GET, "/api/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/verification-codes", "/api/accounts",
                                "/api/sessions", "/api/operator-sessions", "/api/device-sessions").permitAll()
                        .requestMatchers("/api/me", "/api/me/**").hasRole("USER")
                        .requestMatchers(HttpMethod.POST, "/api/pickup-lookup", "/api/parcels/*/pickup-photo",
                                "/api/pickups").hasAnyRole("DEVICE", "OPERATOR")
                        .requestMatchers("/api/station").hasAnyRole("USER", "OPERATOR")
                        .anyRequest().hasRole("OPERATOR"))
                .exceptionHandling(e -> e.authenticationEntryPoint(login).accessDeniedHandler(denied))
                .oauth2ResourceServer(s -> s.authenticationEntryPoint(login).accessDeniedHandler(denied)
                        .jwt(j -> j.jwtAuthenticationConverter(jwt -> new JwtAuthenticationToken(jwt, List.of(
                                new SimpleGrantedAuthority("ROLE_" + jwt.getClaimAsString("role")))))))
                .build();
    }

    @Bean
    BCryptPasswordEncoder passwords() { return new BCryptPasswordEncoder(); }

    @Bean
    SecretKey signingKey(@Value("${JWT_SECRET_BASE64:}") String secret) throws NoSuchAlgorithmException {
        if (secret.isBlank()) return KeyGenerator.getInstance("HmacSHA256").generateKey();
        byte[] key = Base64.getDecoder().decode(secret);
        if (key.length < 32) throw new IllegalArgumentException("JWT 密钥至少 32 字节");
        return new SecretKeySpec(key, "HmacSHA256");
    }

    @Bean
    JwtEncoder encoder(SecretKey key) {
        return new NimbusJwtEncoder(new ImmutableSecret<>(key));
    }

    @Bean
    JwtDecoder jwtDecoder(SecretKey key, LoginSessions sessions) {
        var decoder = NimbusJwtDecoder.withSecretKey(key).build();
        decoder.setJwtValidator(sessions);
        return decoder;
    }
}
