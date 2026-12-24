package vn.rmit.roomscanner.cp.notification;

import java.nio.file.Path;
import java.util.Map;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

abstract class NotificationTestDatabase {
    private static final String OWN_PASSWORD = "notification-test-password";

    private static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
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
                    "NOTIFICATION_DB_PASSWORD", OWN_PASSWORD));

    static {
        SHARED_CLUSTER.start();
    }

    @DynamicPropertySource
    static void sharedCluster(DynamicPropertyRegistry registry) {
        registry.add("NOTIFICATION_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("NOTIFICATION_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("NOTIFICATION_DB_PASSWORD", () -> OWN_PASSWORD);
        registry.add("cp.notification.email.check-interval", () -> "1h");
    }
}
