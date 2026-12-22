package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.service.BookingNotifications;
import vn.rmit.roomscanner.cp.notification.service.EmailDelivery;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.notification.email.provider=resend", "cp.notification.email.resend-api-key=re_test",
        "cp.notification.email.retry-delays=0s,0s,0s"})
class NotificationEmailTests extends NotificationTestDatabase {
    private record Request(String recipient, String idempotencyKey, String text) {
    }

    private static final List<Request> REQUESTS = new CopyOnWriteArrayList<>();
    private static final Map<String, Queue<Integer>> ANSWERS = new ConcurrentHashMap<>();
    private static final HttpServer RESEND = startResend();

    @DynamicPropertySource
    static void resend(DynamicPropertyRegistry registry) {
        registry.add("cp.notification.email.resend-url", () -> "http://127.0.0.1:" + RESEND.getAddress().getPort());
    }

    @Autowired
    private BookingNotifications notifications;

    @Autowired
    private EmailDelivery delivery;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aRepeatedConfirmationSendsOneEmail() {
        BookingDetails booking = booking();

        notifications.confirmed(booking);
        notifications.confirmed(booking);
        delivery.sendDue();
        delivery.sendDue();

        assertThat(requestsFor(booking)).singleElement().satisfies(request -> assertThat(request.text())
                .contains(booking.bookingId(), "Example Hotel", "2027-01-10", "2027-01-12", "120.00 USD"));
        assertThat(emailOf(booking)).containsEntry("status", "SENT").containsEntry("attempt_count", 1);
    }

    @Test
    void temporaryErrorsAreRetriedWithTheSameIdempotencyKey() {
        BookingDetails booking = booking();
        answer(booking, 500, 429, 200);

        notifications.confirmed(booking);
        delivery.sendDue();

        assertThat(requestsFor(booking)).hasSize(3);
        assertThat(requestsFor(booking).stream().map(Request::idempotencyKey).distinct()).hasSize(1);
        assertThat(emailOf(booking)).containsEntry("status", "SENT").containsEntry("attempt_count", 3);
    }

    @Test
    void givesUpAfterThreeRetriesAndKeepsTheInAppNotification() {
        BookingDetails outage = booking();
        BookingDetails refused = booking();
        answer(outage, 503, 503, 503, 503, 200);
        answer(refused, 422, 200);

        notifications.confirmed(outage);
        notifications.confirmed(refused);
        delivery.sendDue();

        assertThat(requestsFor(outage)).hasSize(4);
        assertThat(emailOf(outage)).containsEntry("status", "FAILED")
                .containsEntry("failure_reason", "Resend HTTP 503");
        assertThat(requestsFor(refused)).as("a permanent error is not retried").hasSize(1);
        assertThat(emailOf(refused)).containsEntry("status", "FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM notification WHERE source_id = ? AND channel = 'IN_APP'",
                String.class, outage.bookingId())).isEqualTo("SENT");
    }

    private Map<String, Object> emailOf(BookingDetails booking) {
        return jdbc.queryForMap("SELECT status, attempt_count::int AS attempt_count, failure_reason FROM notification "
                + "WHERE source_id = ? AND channel = 'EMAIL'", booking.bookingId());
    }

    private static List<Request> requestsFor(BookingDetails booking) {
        return REQUESTS.stream().filter(r -> r.recipient().equals(booking.customerEmail())).toList();
    }

    private static void answer(BookingDetails booking, Integer... statuses) {
        ANSWERS.put(booking.customerEmail(), new ConcurrentLinkedQueue<>(List.of(statuses)));
    }

    private static BookingDetails booking() {
        return new BookingDetails(UUID.randomUUID().toString(), UUID.randomUUID(), UUID.randomUUID() + "@example.com",
                "Example Hotel", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");
    }

    private static HttpServer startResend() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/emails", NotificationEmailTests::receive);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void receive(HttpExchange exchange) throws IOException {
        JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes());
        String recipient = body.at("/to/0").asText();
        REQUESTS.add(new Request(recipient, exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                body.get("text").asText()));
        Queue<Integer> answers = ANSWERS.get(recipient);
        Integer status = answers == null ? null : answers.poll();
        exchange.sendResponseHeaders(status == null ? 200 : status, -1);
        exchange.close();
    }
}
