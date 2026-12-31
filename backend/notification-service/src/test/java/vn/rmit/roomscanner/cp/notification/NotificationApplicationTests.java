package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.flywaydb.core.Flyway;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.dao.DuplicateKeyException;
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

/* M2-05: the service starts against the shared cluster built by {@code infra/postgres/init-shared.sh},
 * connects with its own role and connection string, and Flyway applies its migrations on start (M2-05).
 * The shared cp-messaging library is auto-configured with its outbox and inbox tables (M2-06).
 */
@Testcontainers
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class NotificationApplicationTests {

    private static final String OWN_PASSWORD = "notification-test-password";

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
        registry.add("NOTIFICATION_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("NOTIFICATION_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("NOTIFICATION_DB_PASSWORD", () -> OWN_PASSWORD);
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
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("notification_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("notification_db");
    }

    @Test
    void flywayAppliesTheBaselineAndNotificationCoreOnStart() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3", "4", "5");
        assertThat(jdbc.queryForList("SELECT template_code FROM notification_template", String.class))
                .containsExactlyInAnyOrder("BOOKING_CONFIRMED_EMAIL", "BOOKING_CONFIRMED", "BOOKING_CANCELLED",
                        "MEMBERSHIP_ACTIVATED_EMAIL", "MEMBERSHIP_EXPIRED_EMAIL",
                        "BOOKING_RETURN_SUCCEEDED", "BOOKING_RETURN_FAILED", "BOOKING_RETURN_UNSUPPORTED",
                        "EVENT_SUGGESTIONS");
    }

    // A database that already has V4 and a notification, as on the machines before M2-44.
    @Test
    void upgradesADatabaseAtV4AndKeepsItsNotifications() {
        String schema = "upgrade_from_v4";
        migrate(schema, "4");
        jdbc.update("""
                INSERT INTO upgrade_from_v4.notification (notification_id, customer_id, template_code, channel,
                                          source_type, source_id, dedup_key, status, sent_at)
                VALUES (gen_random_uuid(), gen_random_uuid(), 'BOOKING_CONFIRMED', 'IN_APP', 'BOOKING',
                        'b-old', 'BOOKING_CONFIRMED:b-old', 'SENT', now())
                """);

        migrate(schema, "latest");

        assertThat(jdbc.queryForMap("SELECT source_id, details FROM upgrade_from_v4.notification"))
                .containsEntry("source_id", "b-old").containsEntry("details", null);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM upgrade_from_v4.notification_template "
                + "WHERE template_code = 'EVENT_SUGGESTIONS'", Integer.class)).isEqualTo(1);
    }

    private void migrate(String schema, String target) {
        Flyway.configure().dataSource(jdbc.getDataSource()).schemas(schema).locations("classpath:db/migration")
                .target(target).load().migrate();
    }

    @Test
    void theDedupKeyRefusesASecondNotification() {
        String insert = """
                INSERT INTO notification (notification_id, customer_id, template_code, channel, source_type,
                                          source_id, dedup_key, status, sent_at)
                VALUES (gen_random_uuid(), gen_random_uuid(), 'BOOKING_CONFIRMED', 'IN_APP', 'BOOKING',
                        'b-dedup', 'BOOKING_CONFIRMED:b-dedup', 'SENT', now())
                """;

        assertThat(jdbc.update(insert)).isEqualTo(1);
        assertThatThrownBy(() -> jdbc.update(insert)).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void sharedMessagingLibraryIsWiredWithItsOutboxAndInboxTables() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBean(OutboxWriter.class)).isNotNull();
        assertThat(context.getBean(InboxDeduplicator.class)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_cp_messaging "
                + "WHERE version = '1' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class))
                .as("the service's own history holds only its own migrations").isEqualTo(5);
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
        String otherDatabase = "jdbc:postgresql://%s:%d/identity_directory"
                .formatted(SHARED_CLUSTER.getHost(), SHARED_CLUSTER.getMappedPort(5432));

        assertThatThrownBy(() -> DriverManager.getConnection(otherDatabase, "notification_service", OWN_PASSWORD).close())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for database");
    }
}
