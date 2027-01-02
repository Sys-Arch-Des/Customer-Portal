package vn.rmit.roomscanner.cp.membership;

import java.nio.file.Path;
import java.util.Map;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

//One shared cluster, built by {@code infra/postgres/init-shared.sh}, for the tests that extend this class.
abstract  class MembershipTestDatabase {
    private static final String OWN_PASSWORD = "membership-test-password";

    private static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(
                    MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir", "../../infra"),
                            "postgres", "init-shared.sh"), 0755),
                    "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of(
                    "IDENTITY_DB_PASSWORD", "identity-test-password",
                    "RATING_DB_PASSWORD", "rating-test-password",
                    "MEMBERSHIP_DB_PASSWORD", OWN_PASSWORD,
                    "BOOKING_DB_PASSWORD", "booking-test-password",
                    "PAYMENT_DB_PASSWORD", "payment-test-password",
                    "NOTIFICATION_DB_PASSWORD", "notification-test-password"));

    static {
        SHARED_CLUSTER.start();
    }

    @DynamicPropertySource
    static void sharedCluster(DynamicPropertyRegistry registry) {
        registry.add("MEMBERSHIP_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("MEMBERSHIP_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("MEMBERSHIP_DB_PASSWORD", () -> OWN_PASSWORD);
    }
}
