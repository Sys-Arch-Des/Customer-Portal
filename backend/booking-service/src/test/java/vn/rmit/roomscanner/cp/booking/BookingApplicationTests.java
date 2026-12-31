package vn.rmit.roomscanner.cp.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/**
 * M2-05: the service starts against the shared cluster built by {@code infra/postgres/init-shared.sh},
 * connects with its own role and connection string, and Flyway applies its migrations on start (M2-05).
 * The shared cp-messaging library is auto-configured with its outbox and inbox tables (M2-06).
 */
// Closes this class's context with its containers. A cached context would keep polling and consuming in group
// rs.cp.booking, and a later class's container can get the same host port, so it would take that class's messages.
@org.springframework.test.annotation.DirtiesContext(classMode =
        org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.messaging.reply-topics=", "cp.booking.partner-listener.enabled=false"})
class BookingApplicationTests {

    private static final String OWN_PASSWORD = "booking-test-password";

    @Container
    static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir", "../../infra"),
                            "postgres", "init-shared.sh"), 0755),
                    "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of(
                    "IDENTITY_DB_PASSWORD", "identity-test-password",
                    "RATING_DB_PASSWORD", "rating-test-password",
                    "MEMBERSHIP_DB_PASSWORD", "membership-test-password",
                    "BOOKING_DB_PASSWORD", "booking-test-password",
                    "PAYMENT_DB_PASSWORD", "payment-test-password",
                    "NOTIFICATION_DB_PASSWORD", "notification-test-password"));

    @DynamicPropertySource
    static void sharedCluster(DynamicPropertyRegistry registry) {
        registry.add("BOOKING_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("BOOKING_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("BOOKING_DB_PASSWORD", () -> OWN_PASSWORD);
    }

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private OutboxWriter outbox;

    @Test
    void connectsToItsOwnDatabaseWithItsOwnRole() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("booking_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("booking_db");
    }

    @Test
    void flywayAppliesTheBaselineAndBookingCoreOnStart() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3", "3.1", "4", "5", "6", "7", "8");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_active_review", Integer.class)).isZero();
        assertThat(jdbc.queryForList("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public' "
                + "AND table_name IN ('booking_quote', 'booking_order', 'booking_status_history', "
                + "'idempotency_record', 'partner_request', 'booking_cancellation')", String.class)).hasSize(6);
    }

    @Test
    void sharedMessagingLibraryIsWiredWithItsOutboxAndInboxTables() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBean(OutboxWriter.class)).isNotNull();
        assertThat(context.getBean(InboxDeduplicator.class)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_cp_messaging "
                + "WHERE version = '1' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class))
                .as("the service's own history holds only its own migrations").isEqualTo(9);
        assertThat(jdbc.queryForList("SELECT to_regclass('outbox_event')::text, to_regclass('inbox_message')::text"))
                .singleElement().satisfies(row -> assertThat(row.values()).doesNotContainNull());
    }

    @Test
    void outboxWriteJoinsTheServicesJpaTransaction() {
        KafkaEnvelope<Map<String, String>> event = KafkaEnvelope.event("test.event", "corr-jpa",
                Map.of("orderId", "ord-jpa"));
        String count = "SELECT count(*) FROM outbox_event WHERE message_id = ?";

        transaction.executeWithoutResult(status -> {
            outbox.enqueue("test.events", "ord-jpa", event);
            assertThat(jdbc.queryForObject(count, Integer.class, event.messageId())).isEqualTo(1);
            status.setRollbackOnly();
        });

        assertThat(transaction.getTransactionManager()).isInstanceOf(JpaTransactionManager.class);
        assertThat(jdbc.queryForObject(count, Integer.class, event.messageId()))
                .as("rolled back together with the business transaction").isZero();
    }

    @Test
    void cannotConnectToAnotherServicesDatabase() {
        String otherDatabase = "jdbc:postgresql://%s:%d/payment_db"
                .formatted(SHARED_CLUSTER.getHost(), SHARED_CLUSTER.getMappedPort(5432));

        assertThatThrownBy(() -> DriverManager.getConnection(otherDatabase, "booking_service", OWN_PASSWORD).close())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for database");
    }
}
