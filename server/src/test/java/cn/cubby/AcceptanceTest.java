package cn.cubby;

import cn.cubby.common.external.SmsService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.*;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

@SpringBootTest(properties = {"cubby.schedule.enabled=false", "cubby.dev.oper-password=staff-test",
        "cubby.dev.device-secret=device-test"})
@ActiveProfiles("dev")
@AutoConfigureMockMvc
@EnabledIf("databaseAvailable")
public abstract class AcceptanceTest {
    private static final boolean CI = Boolean.parseBoolean(System.getenv("CI"));
    private static final Integer LOCAL_PORT = CI ? null : Integer.getInteger("cubby.test.port");
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:16.16-alpine");

    protected static boolean databaseAvailable() {
        return CI || LOCAL_PORT != null || DockerClientFactory.instance().isDockerAvailable();
    }

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        if (LOCAL_PORT == null) {
            POSTGRES.start();
            registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
            registry.add("spring.datasource.username", POSTGRES::getUsername);
            registry.add("spring.datasource.password", POSTGRES::getPassword);
        } else {
            registry.add("spring.datasource.url", () -> "jdbc:postgresql://127.0.0.1:" + LOCAL_PORT + "/cubby_test");
            registry.add("spring.datasource.username", () -> "cubby");
        }
    }

    @Autowired protected MockMvc mvc;
    @Autowired protected ObjectMapper json;
    @Autowired protected JdbcTemplate db;
    @MockitoBean protected Clock clock;
    @MockitoBean protected SmsService sms;
    protected final AtomicReference<String> lastSms = new AtomicReference<>();
    protected final Instant start = Instant.parse("2026-06-01T02:00:00Z");

    @BeforeEach
    void resetDatabase() {
        db.execute("TRUNCATE auth_session,verification_code,user_account,shelf_location CASCADE");
        db.update("UPDATE device_credential SET disabled_time=NULL");
        db.update("UPDATE operator_credential SET disabled_time=NULL");
        when(clock.getZone()).thenReturn(ZoneId.of("Asia/Shanghai"));
        advance(0);
        when(sms.send(anyString(), anyString())).thenAnswer(invocation -> {
            lastSms.set(invocation.getArgument(1));
            return true;
        });
    }

    protected void advance(int seconds) {
        when(clock.instant()).thenReturn(start.plusSeconds(seconds));
    }

    protected JsonNode request(MockHttpServletRequestBuilder builder, String token, int expected) throws Exception {
        if (token != null) builder.header("Authorization", "Bearer " + token);
        var result = mvc.perform(builder).andReturn().getResponse();
        assertThat(result.getStatus()).as("%s", result.getContentAsString()).isEqualTo(expected);
        return json.readTree(result.getContentAsByteArray());
    }

    protected JsonNode submit(String path, Object body, String token, int status) throws Exception {
        return request(post("/api/" + path).contentType("application/json").content(json.writeValueAsBytes(body)),
                token, status);
    }

    protected String operator() throws Exception {
        return submit("operator-sessions", Map.of("operId","OP01", "credential","staff-test",
                "workstationId","W1"), null, 200).get("accessToken").asText();
    }

    protected String code(String mobile, String purpose) throws Exception {
        submit("verification-codes", Map.of("mobile", mobile, "purpose", purpose), null, 200);
        return lastSms.get();
    }

    protected String register(String mobile) throws Exception {
        return submit("accounts", Map.of("mobile", mobile, "code", code(mobile, "REGISTER")), null, 201)
                .get("accessToken").asText();
    }
}
