package vn.rmit.roomscanner.cp.identity;

import java.nio.file.Path;
import java.util.Map;
import java.util.Base64;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.utility.MountableFile;


public abstract class IdentityTestDatabases {
    protected static final String OWN_PASSWORD = "identity-test-password";

    protected static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(initScript("init-shared.sh"), "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of(
                    "IDENTITY_DB_PASSWORD", OWN_PASSWORD,
                    "RATING_DB_PASSWORD", "rating-test-password",
                    "MEMBERSHIP_DB_PASSWORD", "membership-test-password",
                    "BOOKING_DB_PASSWORD", "booking-test-password",
                    "PAYMENT_DB_PASSWORD", "payment-test-password",
                    "NOTIFICATION_DB_PASSWORD", "notification-test-password"));

    protected static final PostgreSQLContainer<?> SHARD_VN = shard("identity_shard_vn");
    protected static final PostgreSQLContainer<?> SHARD_TH = shard("identity_shard_th");

    static {
        Startables.deepStart(SHARED_CLUSTER, SHARD_VN, SHARD_TH).join();
    }

    @DynamicPropertySource
    static void databases(DynamicPropertyRegistry registry) {
        // Cached Spring contexts each own a directory pool but share one PostgreSQL container.
        // Leave room for Flyway and concurrent registration tests regardless of test order.
        registry.add("spring.datasource.hikari.minimum-idle", () -> 1);
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> 4);
        registry.add("IDENTITY_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("IDENTITY_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("IDENTITY_DB_PASSWORD", () -> OWN_PASSWORD);
        registry.add("IDENTITY_SHARD_1_DSN", () -> shardUrl(SHARD_VN, "identity_shard_vn"));
        registry.add("IDENTITY_SHARD_2_DSN", () -> shardUrl(SHARD_TH, "identity_shard_th"));
        registry.add("JWE_KEY_BASE64", () -> Base64.getEncoder().encodeToString(new byte[32]));
    }

    protected static JdbcTemplate shardJdbc(PostgreSQLContainer<?> shard, String database) {
        return new JdbcTemplate(new DriverManagerDataSource(shardUrl(shard, database), "identity_service", OWN_PASSWORD));
    }

    private static String shardUrl(PostgreSQLContainer<?> shard, String database) {
        return "jdbc:postgresql://%s:%d/%s".formatted(shard.getHost(), shard.getMappedPort(5432), database);
    }

    private static PostgreSQLContainer<?> shard(String database) {
        return new PostgreSQLContainer<>("postgres:17-alpine")
                .withCopyFileToContainer(initScript("init-shard.sh"), "/docker-entrypoint-initdb.d/01-init-shard.sh")
                .withEnv(Map.of(
                        "SHARD_DB", database,
                        "SHARD_ROLE", "identity_service",
                        "SHARD_ROLE_PASSWORD", OWN_PASSWORD));
    }

    private static MountableFile initScript(String name) {
        return MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir", "../../infra"), "postgres", name),
                0755);
    }
}
