package vn.rmit.roomscanner.cp.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/**
 * M2-05: the service starts against the shared cluster built by {@code infra/postgres/init-shared.sh},
 * connects with its own role and connection string, and Flyway applies its migrations on start (M2-05).
 * The shared cp-messaging library is auto-configured with its outbox and inbox tables (M2-06).
 * The databases come from {@link IdentityTestDatabases}, which also starts both account shards (M2-13).
 */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class IdentityApplicationTests extends IdentityTestDatabases {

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
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("identity_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("identity_directory");
    }

    @Test
    void flywayAppliesTheBaselineOnStart() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
    }

    @Test
    void sharedMessagingLibraryIsWiredWithItsOutboxAndInboxTables() {
        assertThat(context.getBean(RequestReplyClient.class).policy()).isEqualTo(RetryPolicy.DEFAULT);
        assertThat(context.getBean(OutboxWriter.class)).isNotNull();
        assertThat(context.getBean(InboxDeduplicator.class)).isNotNull();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history_cp_messaging "
                + "WHERE version = '1' AND success", Integer.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM flyway_schema_history", Integer.class))
                .as("the service's own history holds only its own migrations (V1 to V3)").isEqualTo(3);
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

        assertThatThrownBy(() -> DriverManager.getConnection(otherDatabase, "identity_service", OWN_PASSWORD).close())
                .isInstanceOf(SQLException.class)
                .hasMessageContaining("permission denied for database");
    }
}
