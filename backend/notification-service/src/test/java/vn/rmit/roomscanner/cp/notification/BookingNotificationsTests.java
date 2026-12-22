package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;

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

import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;

@Testcontainers
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
    "check-interval=1h}"})
class BookingNotificationsTests {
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
                    "NOTIFICATION_DB_PASSWORD", OWN_PASSWORD));

    @DynamicPropertySource
    static void sharedCluster(DynamicPropertyRegistry registry) {
        registry.add("NOTIFICATION_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("NOTIFICATION_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("NOTIFICATION_DB_PASSWORD", () -> OWN_PASSWORD);
    }

    @Autowired
    private BookingNotifications notifications;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aRepeatedConfirmationStoresOneInAppNotificationAndOneEmail() {
        BookingDetails booking = booking("minh@example.com");

        notifications.confirmed(booking);
        notifications.confirmed(booking);

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CONFIRMED", "BOOKING_CONFIRMED_EMAIL");
        assertThat(jdbc.queryForMap("SELECT status, recipient, payload->>'total' AS total FROM notification "
                + "WHERE source_id = ? AND channel = 'EMAIL'", booking.bookingId()))
                .containsEntry("status", "PENDING")
                .containsEntry("recipient", "minh@example.com")
                .containsEntry("total", "120.00 USD");
    }

    @Test
    void aCancellationIsShownInTheAppWithoutAnEmail() {
        BookingDetails booking = booking("minh@example.com");

        notifications.cancelled(booking);

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CANCELLED");
    }

    @Test
    void aMissingEmailAddressDoesNotLoseTheInAppNotification() {
        BookingDetails booking = booking(null);

        notifications.confirmed(booking);

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CONFIRMED");
    }

    private java.util.List<String> templatesOf(BookingDetails booking) {
        return jdbc.queryForList("SELECT template_code FROM notification WHERE source_id = ? ORDER BY template_code",
                String.class, booking.bookingId());
    }

    private static BookingDetails booking(String email) {
        return new BookingDetails(UUID.randomUUID().toString(), UUID.randomUUID(), email, "Example Hotel",
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");
    }
}
