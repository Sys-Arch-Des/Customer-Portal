package vn.rmit.roomscanner.cp.payment;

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
import org.springframework.dao.DataIntegrityViolationException;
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
@Testcontainers
@SpringBootTest(properties = {"cp.payment.fx.vietcombank.enabled=false", "eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.payment.operation-listener.enabled=false"})
class PaymentApplicationTests {

    private static final String OWN_PASSWORD = "payment-test-password";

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
        registry.add("PAYMENT_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("PAYMENT_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("PAYMENT_DB_PASSWORD", () -> OWN_PASSWORD);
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
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("payment_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("payment_db");
    }

    @Test
    void flywayAppliesTheBaselineAndThePaymentCoreOnStart() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history WHERE success ORDER BY installed_rank",
                String.class)).containsExactly("1", "2", "3", "4", "5", "6", "7", "8", "9", "10");
        assertThat(jdbc.queryForList("SELECT to_regclass('payment_transaction')::text, "
                + "to_regclass('payment_gateway_event')::text, to_regclass('payment_refund')::text, "
                + "to_regclass('payment_operation')::text, to_regclass('provider_account')::text")).singleElement()
                .satisfies(row -> assertThat(row.values()).doesNotContainNull());
    }

    @Test
    void convertedAttemptsRequireAPositiveRateAndOnlyPayPalHasAQuoteId() {
        assertThat(insertConvertedAttempt("PAYPAL", 25400, "quote-1")).isOne();
        assertThat(insertConvertedAttempt("FIXED", 25400, null)).isOne();
        assertThat(insertConvertedAttempt("VIETCOMBANK", 25400, null)).isOne();

        assertInvalidFx("FIXED", null, null);
        assertInvalidFx("PAYPAL", null, "quote-1");
        assertInvalidFx("VIETCOMBANK", 0, null);
        assertInvalidFx("FIXED", -1, null);
        assertInvalidFx("FIXED", Double.NaN, null);
        assertInvalidFx(null, 25400, null);
        assertInvalidFx("PAYPAL", 25400, null);
        assertInvalidFx("PAYPAL", 25400, "");
        assertInvalidFx("PAYPAL", 25400, " \t\n");
        assertInvalidFx("FIXED", 25400, "quote-1");
        assertInvalidFx("VIETCOMBANK", 25400, "quote-1");
    }

    private void assertInvalidFx(String source, Number rate, String quoteId) {
        assertThatThrownBy(() -> insertConvertedAttempt(source, rate, quoteId))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("payment_transaction_fx_locked");
    }

    private int insertConvertedAttempt(String source, Number rate, String quoteId) {
        return jdbc.update("""
                INSERT INTO payment_transaction (payment_id, customer_id, purpose, purpose_ref_id,
                    amount_minor, currency, gateway, status, idempotency_key, request_hash, pay_by,
                    charge_amount_minor, charge_currency, fx_source, fx_rate, fx_quote_id)
                VALUES (gen_random_uuid(), gen_random_uuid(), 'BOOKING', gen_random_uuid(),
                    25400, 'VND', 'PAYPAL', 'CREATED', 'fx-test', 'hash', now() + interval '5 minutes',
                    100, 'USD', ?, ?, ?)
                """, source, rate, quoteId);
    }

    @Test
    void sharedMessagingLibraryIsWiredWithItsOutboxAndInboxTables() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBean(OutboxWriter.class)).isNotNull();
        assertThat(context.getBean(InboxDeduplicator.class)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_cp_messaging "
                + "WHERE version = '1' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class))
                .as("the service's own history holds only its own migrations").isEqualTo(10);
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
        String otherDatabase = "jdbc:postgresql://%s:%d/booking_db"
                .formatted(SHARED_CLUSTER.getHost(), SHARED_CLUSTER.getMappedPort(5432));

        assertThatThrownBy(() -> DriverManager.getConnection(otherDatabase, "payment_service", OWN_PASSWORD).close())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for database");
    }
}
