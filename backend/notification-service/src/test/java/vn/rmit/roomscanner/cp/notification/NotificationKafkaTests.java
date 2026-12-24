package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.notification.messaging.BookingStatusListener;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class NotificationKafkaTests extends NotificationTestDatabase {
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    private static final KafkaTemplate<String, String> BOOKING;

    static {
        KAFKA.start();
        try (AdminClient admin = AdminClient.create(
                Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(BookingStatusListener.TOPIC, 1, (short) 1))).all().get();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        BOOKING = new KafkaTemplate<>(new DefaultKafkaProducerFactory<>(
                Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()),
                new StringSerializer(), new StringSerializer()));
    }

    @DynamicPropertySource
    static void kafka(DynamicPropertyRegistry registry) {
        registry.add("KAFKA_BOOTSTRAP", KAFKA::getBootstrapServers);
    }

    private final EnvelopeCodec codec = new EnvelopeCodec();

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aConfirmedBookingGetsOneInAppNotificationAndOneEmailHoweverOftenItIsSent() throws Exception {
        String booking = UUID.randomUUID().toString();
        String message = status(booking, "CONFIRMED", 2, "Example Hotel");

        publish(booking, message);
        publish(booking, message);                                              // redelivery, same messageId
        publish(booking, status(booking, "CONFIRMED", 2, "Example Hotel"));     // new messageId, same version
        handleEverythingSent();

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CONFIRMED", "BOOKING_CONFIRMED_EMAIL");
    }

    @Test
    void anOlderVersionDoesNotOverrideACancellation() throws Exception {
        String booking = UUID.randomUUID().toString();

        publish(booking, status(booking, "CANCELLED", 3, "Example Hotel"));
        publish(booking, status(booking, "CONFIRMED", 2, "Example Hotel"));
        handleEverythingSent();

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CANCELLED");
    }

    @Test
    void aMissingProviderNameUsesGenericWording() throws Exception {
        String booking = UUID.randomUUID().toString();

        publish(booking, status(booking, "CONFIRMED", 2, null));
        handleEverythingSent();

        assertThat(jdbc.queryForObject("SELECT payload->>'atProperty' FROM notification "
                + "WHERE source_id = ? AND channel = 'IN_APP'", String.class, booking)).isEmpty();
    }

    @Test
    void unreadableMessagesAreSkipped() throws Exception {
        String booking = UUID.randomUUID().toString();

        publish(booking, "not json");
        publish(booking, status(booking, "COMPLETED", 1, null));
        publish(booking, status(booking, "CONFIRMED", 2, "Example Hotel"));
        handleEverythingSent();

        assertThat(templatesOf(booking)).containsExactly("BOOKING_CONFIRMED", "BOOKING_CONFIRMED_EMAIL");
    }

    // The length check stops the first one. Only the database refuses the second one: text cannot hold a NUL.
    @Test
    void valuesTheDatabaseRefusesDoNotBlockLaterMessages() throws Exception {
        String tooLong = "x".repeat(70);
        String withNul = "bad\0id";

        publish(tooLong, status(tooLong, "CONFIRMED", 2, "Example Hotel"));
        publish(withNul, status(withNul, "CONFIRMED", 2, "Example Hotel"));
        handleEverythingSent();

        assertThat(templatesOf(tooLong)).isEmpty();
    }

    // The topic has one partition, so once this last booking is stored, everything before it was handled.
    private void handleEverythingSent() throws Exception {
        String last = UUID.randomUUID().toString();
        publish(last, status(last, "CANCELLED", 1, null));
        Instant deadline = Instant.now().plusSeconds(20);
        while (templatesOf(last).isEmpty()) {
            assertThat(Instant.now()).as("messages handled in time").isBefore(deadline);
            Thread.sleep(100);
        }
    }

    private static void publish(String booking, String json) throws Exception {
        BOOKING.send(BookingStatusListener.TOPIC, booking, json).get();
    }

    private String status(String booking, String status, long version, String providerName) {
        Map<String, Object> payload = new HashMap<>(Map.of(
                "bookingId", booking, "orderId", UUID.randomUUID().toString(),
                "customerId", UUID.randomUUID().toString(), "providerId", "p-1",
                "checkIn", "2027-01-10", "checkOut", "2027-01-12",
                "total", Map.of("amount", 9000, "currency", "USD"),
                "status", status, "reservationVersion", version, "occurredAt", "2027-01-05T03:04:59Z"));
        payload.put("providerName", providerName);
        return codec.encode(KafkaEnvelope.event("booking.status.changed", booking, payload));
    }

    private List<String> templatesOf(String booking) {
        return jdbc.queryForList("SELECT template_code FROM notification WHERE source_id = ? ORDER BY template_code",
                String.class, booking);
    }
}
