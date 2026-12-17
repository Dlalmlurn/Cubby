package cn.cubby;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;

import static org.assertj.core.api.Assertions.assertThat;

@Testcontainers(disabledWithoutDocker = true)
class MigrationTest {
    @Container
    static final PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:16.16-alpine");

    @Test
    void migratesEmptyDatabaseAndValidatesChecksums() {
        var flyway = Flyway.configure()
                .dataSource(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword())
                .load();
        flyway.migrate();
        flyway.validate();
        assertThat(flyway.info().applied()).extracting(m -> m.getScript())
                .containsExactly(
                        "V1__init.sql",
                        "V2__notice_message.sql",
                        "V3__parcel_inbound_oper.sql",
                        "V4__parcel_waybill_redelivery.sql",
                        "V5__account_auth.sql",
                        "V6__outbound_requests_and_sms.sql",
                        "V7__exception_event.sql");
        assertThat(flyway.info().pending()).isEmpty();
    }
}
