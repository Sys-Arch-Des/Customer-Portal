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

import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;

@Testcontainers
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.notification.email.check-interval=1h"})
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
        BookingDetails booking = booking("Example Hotel");

        notifications.confirmed(booking);
        notifications.confirmed(booking);

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CONFIRMED", "BOOKING_CONFIRMED_EMAIL");
        assertThat(emailOf(booking)).containsEntry("status", "PENDING").containsEntry("total", "120.00 USD")
                .containsEntry("property", "Property: Example Hotel\n");
    }

    @Test
    void aMissingPropertyNameIsLeftOut() {
        BookingDetails booking = booking(null);

        notifications.confirmed(booking);

        assertThat(emailOf(booking)).containsEntry("property", "");
    }

    @Test
    void aCancellationIsShownInTheAppAndStopsTheUnsentEmail() {
        BookingDetails booking = booking("Example Hotel");

        notifications.confirmed(booking);
        notifications.cancelled(booking);

        assertThat(templatesOf(booking))
                .containsExactly("BOOKING_CANCELLED", "BOOKING_CONFIRMED", "BOOKING_CONFIRMED_EMAIL");
        assertThat(emailOf(booking)).containsEntry("status", "FAILED");
    }

    @Test
    void aReturnOutcomeIsStoredOnceAndPushedOnceInTheWordingOfFigma() {
        BookingDetails booking = booking("Pine House Đà Lạt");

        notifications.cancelled(booking);
        notifications.returnOutcome(booking, TemplateCode.BOOKING_RETURN_SUCCEEDED);
        notifications.returnOutcome(booking, TemplateCode.BOOKING_RETURN_SUCCEEDED);

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CANCELLED", "BOOKING_RETURN_SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT t.subject_template FROM notification n JOIN notification_template t "
                + "USING (template_code) WHERE n.source_id = ? AND n.template_code = 'BOOKING_RETURN_SUCCEEDED'",
                String.class, booking.bookingId())).isEqualTo("Your return payment is complete");
    }

    private java.util.List<String> templatesOf(BookingDetails booking) {
        return jdbc.queryForList("SELECT template_code FROM notification WHERE source_id = ? ORDER BY template_code",
                String.class, booking.bookingId());
    }

    private Map<String, Object> emailOf(BookingDetails booking) {
        return jdbc.queryForMap("SELECT status, payload->>'total' AS total, payload->>'propertyLine' AS property "
                + "FROM notification WHERE source_id = ? AND channel = 'EMAIL'", booking.bookingId());
    }

    private static BookingDetails booking(String providerName) {
        return new BookingDetails(UUID.randomUUID().toString(), UUID.randomUUID(), providerName,
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");
    }
}