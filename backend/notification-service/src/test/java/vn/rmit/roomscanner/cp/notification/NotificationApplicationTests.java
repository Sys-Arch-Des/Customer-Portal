package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

/**
 * M2-05: the service starts against the shared cluster built by {@code infra/postgres/init-shared.sh},
 * connects with its own role and connection string, and Flyway applies its migrations on start.
 */
@Testcontainers
@SpringBootTest(properties = "eureka.client.enabled=false")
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

    @Test
    void connectsToItsOwnDatabaseWithItsOwnRole() {
        assertThat(jdbc.queryForObject("SELECT current_user", String.class)).isEqualTo("notification_service");
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).isEqualTo("notification_db");
    }

    @Test
    void flywayAppliesTheBaselineOnStart() {
        Integer applied = jdbc.queryForObject(
                "SELECT count(*) FROM flyway_schema_history WHERE version = '1' AND success", Integer.class);
        assertThat(applied).isEqualTo(1);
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
