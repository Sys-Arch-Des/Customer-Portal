package vn.rmit.roomscanner.cp.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.notification.messaging.MembershipStatusListener;

/** M2-34: one confirmation email per booking, retried on temporary errors. A local server plays Resend and Identity. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.notification.email.provider=resend", "cp.notification.email.resend-api-key=re_test",
        "cp.notification.email.retry-delays=0s,0s,0s", "cp.notification.identity.load-balanced=false"})
class NotificationEmailTests extends NotificationTestDatabase {

    private record Request(String recipient, String idempotencyKey, String text) {
    }

    private static final List<Request> REQUESTS = new CopyOnWriteArrayList<>();
    private static final Map<String, Queue<Integer>> RESEND_ANSWERS = new ConcurrentHashMap<>();
    private static final Map<String, Queue<Integer>> IDENTITY_ANSWERS = new ConcurrentHashMap<>();
    private static final Map<String, String> CHANGED_EMAILS = new ConcurrentHashMap<>();
    private static final Map<String, Runnable> DURING_SEND = new ConcurrentHashMap<>();
    private static final HttpServer SERVER = startServer();

    @DynamicPropertySource
    static void stubs(DynamicPropertyRegistry registry) {
        String url = "http://127.0.0.1:" + SERVER.getAddress().getPort();
        registry.add("cp.notification.email.resend-url", () -> url);
        registry.add("cp.notification.identity.url", () -> url);
    }

    @Autowired
    private BookingNotifications notifications;

    @Autowired
    private EmailDelivery delivery;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void aRepeatedConfirmationSendsOneEmailToTheCurrentAddress() {
        BookingDetails booking = booking();

        notifications.confirmed(booking);
        notifications.confirmed(booking);
        String changed = "new-" + email(booking);
        CHANGED_EMAILS.put(booking.customerId().toString(), changed);
        delivery.sendDue();
        delivery.sendDue();

        assertThat(requestsTo(email(booking))).isEmpty();
        assertThat(requestsTo(changed)).singleElement().satisfies(request -> assertThat(request.text())
                .contains(booking.bookingId(), "Example Hotel", "2027-01-10", "2027-01-12", "120.00 USD"));
        assertThat(emailOf(booking)).containsEntry("status", "SENT").containsEntry("attempt_count", 1);
    }

    @Test
    void temporaryErrorsAreRetriedWithTheSameIdempotencyKey() {
        BookingDetails booking = booking();
        RESEND_ANSWERS.put(email(booking), answers(500, 429, 200));

        notifications.confirmed(booking);
        delivery.sendDue();

        assertThat(requestsTo(email(booking))).hasSize(3);
        assertThat(requestsTo(email(booking)).stream().map(Request::idempotencyKey).distinct()).hasSize(1);
        assertThat(emailOf(booking)).containsEntry("status", "SENT").containsEntry("attempt_count", 3);
    }

    @Test
    void givesUpAfterThreeRetriesAndKeepsTheInAppNotification() {
        BookingDetails outage = booking();
        BookingDetails refused = booking();
        RESEND_ANSWERS.put(email(outage), answers(503, 503, 503, 503, 200));
        RESEND_ANSWERS.put(email(refused), answers(422, 200));

        notifications.confirmed(outage);
        notifications.confirmed(refused);
        delivery.sendDue();

        assertThat(requestsTo(email(outage))).hasSize(4);
        assertThat(emailOf(outage)).containsEntry("status", "FAILED")
                .containsEntry("failure_reason", "Resend HTTP 503");
        assertThat(requestsTo(email(refused))).as("a permanent error is not retried").hasSize(1);
        assertThat(emailOf(refused)).containsEntry("status", "FAILED");
        assertThat(jdbc.queryForObject("SELECT status FROM notification WHERE source_id = ? AND channel = 'IN_APP'",
                String.class, outage.bookingId())).isEqualTo("SENT");
    }

    @Test
    void anIdentityOutageIsRetriedAndAnUnknownCustomerIsNot() {
        BookingDetails outage = booking();
        BookingDetails unknown = booking();
        IDENTITY_ANSWERS.put(outage.customerId().toString(), answers(503, 200));
        IDENTITY_ANSWERS.put(unknown.customerId().toString(), answers(404));

        notifications.confirmed(outage);
        notifications.confirmed(unknown);
        delivery.sendDue();

        assertThat(emailOf(outage)).containsEntry("status", "SENT").containsEntry("attempt_count", 2);
        assertThat(emailOf(unknown)).containsEntry("status", "FAILED").containsEntry("attempt_count", 1);
        assertThat(requestsTo(email(unknown))).isEmpty();
    }

    @Test
    void aCancellationDuringTheSendKeepsTheRealOutcome() {
        BookingDetails accepted = booking();
        BookingDetails unavailable = booking();
        RESEND_ANSWERS.put(email(unavailable), answers(503, 200));
        DURING_SEND.put(email(accepted), () -> notifications.cancelled(accepted));
        DURING_SEND.put(email(unavailable), () -> notifications.cancelled(unavailable));

        notifications.confirmed(accepted);
        notifications.confirmed(unavailable);
        delivery.sendDue();

        assertThat(emailOf(accepted)).containsEntry("status", "SENT").containsEntry("failure_reason", null);
        assertThat(requestsTo(email(unavailable))).as("not retried after the cancellation").hasSize(1);
        assertThat(emailOf(unavailable)).containsEntry("status", "FAILED")
                .containsEntry("failure_reason", "Booking cancelled");
    }

    @Test
    void aCancellationStopsAnEmailThatWaitsForARetry() {
        BookingDetails booking = booking();
        notifications.confirmed(booking);
        jdbc.update("UPDATE notification SET attempt_count = 1, next_attempt_at = now() + interval '5 minutes' "
                + "WHERE source_id = ? AND channel = 'EMAIL'", booking.bookingId());

        notifications.cancelled(booking);

        assertThat(emailOf(booking)).containsEntry("status", "FAILED")
                .containsEntry("failure_reason", "Booking cancelled");
    }

    //M2-35: Membership's events through the listener, the database and the mail provider.
    @Test
    void premiumSendsOneEmailWhenItStartsAndOneWhenItEnds(@Autowired MembershipStatusListener membership) {
        UUID customer = UUID.randomUUID();
        UUID subscription = UUID.randomUUID();
        String activated = membershipEvent(subscription, customer, "ACTIVE");

        membership.onMessage(activated);
        membership.onMessage(activated);                                              // redelivery, same messageId
        membership.onMessage(membershipEvent(subscription, customer, "ACTIVE"));      // new messageId, same change
        membership.onMessage(membershipEvent(subscription, customer, "EXPIRED"));
        delivery.sendDue();

        assertThat(requestsTo(customer + "@example.com")).extracting(Request::text).satisfiesExactlyInAnyOrder(
                text -> assertThat(text).contains("is active", "2026-12-26", "2027-12-26", "100.00 USD"),
                text -> assertThat(text).contains("ended on 2027-12-26"));
    }

    @Test
    void unusableMembershipEventsAreSkipped(@Autowired MembershipStatusListener membership) {
        UUID customer = UUID.randomUUID();

        membership.onMessage("not json");
        membership.onMessage(membershipEvent(UUID.randomUUID(), customer, "PAUSED"));
        membership.onMessage(new EnvelopeCodec().encode(KafkaEnvelope.event("membership.status.changed", "c-1",
                Map.of("customerId", customer, "status", "ACTIVE"))));

        assertThat(jdbc.queryForObject("SELECT count(*) FROM notification WHERE customer_id = ?", Integer.class,
                customer)).isZero();
    }

    private static String membershipEvent(UUID subscription, UUID customer, String status) {
        return new EnvelopeCodec().encode(KafkaEnvelope.event("membership.status.changed", subscription.toString(),
                Map.of("subscriptionId", subscription, "customerId", customer, "status", status,
                        "periodStart", "2026-12-26T03:00:00Z", "periodEnd", "2027-12-26T03:00:00Z",
                        "amount", Map.of("amount", 10_000, "currency", "USD"))));
    }

    private Map<String, Object> emailOf(BookingDetails booking) {
        return jdbc.queryForMap("SELECT status, attempt_count::int AS attempt_count, failure_reason FROM notification "
                + "WHERE source_id = ? AND channel = 'EMAIL'", booking.bookingId());
    }

    private static List<Request> requestsTo(String email) {
        return REQUESTS.stream().filter(r -> r.recipient().equals(email)).toList();
    }

    private static Queue<Integer> answers(Integer... statuses) {
        return new ConcurrentLinkedQueue<>(List.of(statuses));
    }

    private static String email(BookingDetails booking) {
        return booking.customerId() + "@example.com";
    }

    private static BookingDetails booking() {
        return new BookingDetails(UUID.randomUUID().toString(), UUID.randomUUID(), "Example Hotel",
                LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 12), 12000, "USD");
    }

    private static HttpServer startServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/emails", NotificationEmailTests::resend);
            server.createContext("/internal/v1/customers/", NotificationEmailTests::identity);
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void resend(HttpExchange exchange) throws IOException {
        JsonNode body = new ObjectMapper().readTree(exchange.getRequestBody().readAllBytes());
        String recipient = body.at("/to/0").asText();
        REQUESTS.add(new Request(recipient, exchange.getRequestHeaders().getFirst("Idempotency-Key"),
                body.get("text").asText()));
        DURING_SEND.getOrDefault(recipient, () -> { }).run();
        exchange.sendResponseHeaders(next(RESEND_ANSWERS, recipient), -1);
        exchange.close();
    }

    private static void identity(HttpExchange exchange) throws IOException {
        String customerId = exchange.getRequestURI().getPath().split("/")[4];
        int status = next(IDENTITY_ANSWERS, customerId);
        if (status != 200) {
            exchange.sendResponseHeaders(status, -1);
            exchange.close();
            return;
        }
        String email = CHANGED_EMAILS.getOrDefault(customerId, customerId + "@example.com");
        byte[] body = ("{\"email\":\"" + email + "\"}").getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, body.length);
        exchange.getResponseBody().write(body);
        exchange.close();
    }

    private static int next(Map<String, Queue<Integer>> answers, String key) {
        Queue<Integer> queue = answers.get(key);
        Integer status = queue == null ? null : queue.poll();
        return status == null ? 200 : status;
    }
}