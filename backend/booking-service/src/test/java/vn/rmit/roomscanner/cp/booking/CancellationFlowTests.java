package vn.rmit.roomscanner.cp.booking;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Function;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;

/**
 * M2-40 inside Booking: HTTP-22 → PP-05 → decision, CP-01 cancellations with the payment mirror, the
 * {@code returnStatus} on {@code booking.status.changed} and Payment's binding read. A Kafka container stands in for
 * Machine 4 and a listener plays PP Booking; a local HTTP server plays Payment's checkout and Identity.
 */
// Closes this class's context with its containers. A cached context would keep polling and consuming in group
// rs.cp.booking, and a later class's container can get the same host port, so it would take that class's messages.
@org.springframework.test.annotation.DirtiesContext(classMode =
        org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cp.messaging.retry.reply-timeout=1s",
        "cp.messaging.retry.max-resends=1",
        "cp.messaging.outbox.poll-interval=100ms",
        "cp.booking.payment.load-balanced=false",
        "cp.booking.payment.timeout=2s",
        "cp.booking.identity.load-balanced=false",
        "cp.booking.submission.check-interval=100ms",
        "cp.booking.cancellation.resend-after=2s",
        "cp.booking.cancellation.max-attempts=2",
        "cp.booking.cancellation.backoff=400ms",
        "cp.booking.cancellation.max-backoff=800ms",
        "cp.booking.cancellation.check-interval=100ms"})
class CancellationFlowTests {

    static final String REQUESTS = KafkaOperations.PP_08_QUOTE.requestTopic();
    static final String REPLIES = KafkaOperations.PP_08_QUOTE.replyTopic();
    static final String OUTCOMES = KafkaOperations.CP_01_BOOKING_OUTCOME.topic();
    static final String PAYMENT_EVENTS = "rs.cp.payment.events";
    static final String CANCEL = KafkaOperations.PP_05_CANCEL_BOOKING.requestType();

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @Container
    static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir",
                    "../../infra"), "postgres", "init-shared.sh"), 0755), "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of("IDENTITY_DB_PASSWORD", "x1", "RATING_DB_PASSWORD", "x2", "MEMBERSHIP_DB_PASSWORD", "x3",
                    "BOOKING_DB_PASSWORD", "booking-test-password", "PAYMENT_DB_PASSWORD", "x5",
                    "NOTIFICATION_DB_PASSWORD", "x6"));

    static final Stubs STUBS = new Stubs();

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("BOOKING_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("BOOKING_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("BOOKING_DB_PASSWORD", () -> "booking-test-password");
        registry.add("cp.booking.payment.base-url", STUBS::url);
        registry.add("cp.booking.identity.base-url", STUBS::url);
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(REQUESTS, 3, (short) 1), new NewTopic(REPLIES, 3, (short) 1),
                            new NewTopic(OUTCOMES, 3, (short) 1), new NewTopic(PAYMENT_EVENTS, 3, (short) 1),
                            new NewTopic("rs.cp.booking.events", 3, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        }
    }

    @AfterAll
    static void stopStubs() {
        STUBS.server.stop(0);
    }

    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    EnvelopeCodec codec;

    final ObjectMapper json = new ObjectMapper();
    final List<KafkaEnvelope<JsonNode>> pp = new CopyOnWriteArrayList<>();
    /** Kafka key of every request PP received, by messageId. */
    final Map<String, String> keys = new ConcurrentHashMap<>();
    /** PP's answer to PP-05 for the current test; null stays silent. */
    volatile Function<KafkaEnvelope<JsonNode>, ReplyPayload<?>> cancel = request -> null;
    KafkaMessageListenerContainer<String, String> partner;

    @BeforeEach
    void startPartner() throws Exception {
        cancel = request -> null;
        ContainerProperties properties = new ContainerProperties(REQUESTS);
        properties.setGroupId("pp-booking-" + UUID.randomUUID());
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> {
            KafkaEnvelope<JsonNode> request = codec.decode(record.value());
            pp.add(request);
            keys.put(request.messageId(), record.key());
            String type = request.type();
            ReplyPayload<?> reply;
            String replyType;
            if (type.equals(KafkaOperations.PP_08_QUOTE.requestType())) {
                reply = ReplyPayload.ok(quoteReply(request));
                replyType = KafkaOperations.PP_08_QUOTE.replyType();
            } else if (type.equals(KafkaOperations.PP_04_CREATE_BOOKING.requestType())) {
                reply = ReplyPayload.ok(accepted(request));
                replyType = KafkaOperations.PP_04_CREATE_BOOKING.replyType();
            } else if (type.equals(CANCEL)) {
                reply = cancel.apply(request);
                replyType = KafkaOperations.PP_05_CANCEL_BOOKING.replyType();
            } else {
                return;
            }
            if (reply != null) {
                kafka.send(REPLIES, record.key(), codec.encode(request.reply(replyType, reply)));
            }
        });
        partner = new KafkaMessageListenerContainer<>(new DefaultKafkaConsumerFactory<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()), new StringDeserializer(),
                new StringDeserializer()), properties);
        partner.start();
        waitUntil(() -> partner.getAssignedPartitions() != null && !partner.getAssignedPartitions().isEmpty(),
                "PP responder assignment");
    }

    @AfterEach
    void stopPartner() {
        partner.stop();
    }

    // ---------------------------------------------------------------- HTTP-22 → PP-05 accepted

    @Test
    void aCancellationIsSentOnceAndPpsAcceptanceCancelsTheBooking() throws Exception {
        Order order = confirmedBooking();
        assertThat(jdbc.queryForObject("SELECT pp_payment_status FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id())).as("mirror from the PP-04 reply").isEqualTo("SUCCEEDED");

        MockHttpServletResponse first = cancel(order.customer(), order.bookingId(), "key-a-" + order.id(),
                "{\"reason\":\"Plans changed\"}");
        assertThat(first.getStatus()).as(first.getContentAsString()).isEqualTo(202);
        JsonNode data = tree(first.getContentAsString()).path("data");
        String cancellationId = data.path("cancellationId").asText();
        assertThat(data.path("bookingId").asText()).isEqualTo(order.bookingId());
        assertThat(data.path("cancellationStatus").asText()).isEqualTo("REQUESTED");
        assertThat(data.path("reservationStatus").asText()).as("Figma 'Request sent': reservation still Confirmed")
                .isEqualTo("APPROVED");

        MockHttpServletResponse replay = cancel(order.customer(), order.bookingId(), "key-a-" + order.id(),
                "{\"reason\":\"Plans changed\"}");
        assertThat(replay.getStatus()).isEqualTo(202);
        assertThat(tree(replay.getContentAsString())).isEqualTo(tree(first.getContentAsString()));
        assertThat(error(cancel(order.customer(), order.bookingId(), "key-a-" + order.id(), "{\"reason\":\"Other\"}")))
                .isEqualTo("409 IDEMPOTENCY_CONFLICT");
        JsonNode second = tree(cancel(order.customer(), order.bookingId(), "key-b-" + order.id(), null)
                .getContentAsString()).path("data");
        assertThat(second.path("cancellationId").asText()).as("one open request per booking").isEqualTo(cancellationId);
        assertThat(error(cancel(UUID.randomUUID().toString(), order.bookingId(), "key-c-" + order.id(), null)))
                .as("another customer's booking").isEqualTo("404 BOOKING_NOT_FOUND");

        waitUntil(() -> !cancels(order).isEmpty(), "PP-05 sent");
        Thread.sleep(300);
        List<KafkaEnvelope<JsonNode>> sent = cancels(order);
        assertThat(sent).as("one PP-05 before the resend time").hasSize(1);
        KafkaEnvelope<JsonNode> request = sent.getFirst();
        assertThat(request.payload()).isEqualTo(tree("""
                {"cancellationId":"%s","platformId":"platform-14","bookingId":"%s","customerId":"%s",
                 "reason":"Plans changed"}""".formatted(cancellationId, order.bookingId(), order.customer())));
        assertThat(keys.get(request.messageId())).as("keyed by PP's bookingId").isEqualTo(order.bookingId());
        assertThat(cancellationStatus(cancellationId)).isEqualTo("REQUESTED");

        reply(request, ReplyPayload.ok(cancelled(order, 3, "CANCELLED_BY_CUSTOMER", "PENDING", null)));
        waitUntil(() -> "ACCEPTED".equals(cancellationStatus(cancellationId)), "PP-05 accepted");
        assertThat(reservationStatus(order)).isEqualTo("CANCELLED_BY_CUSTOMER");
        assertThat(jdbc.queryForMap("SELECT last_pp_outcome_version, return_payout_status FROM booking_order "
                + "WHERE booking_id = ?::uuid", order.id())).containsEntry("last_pp_outcome_version", 3L)
                .containsEntry("return_payout_status", "PENDING");
        assertThat(jdbc.queryForObject("SELECT pp_property_time_zone FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id())).as("the PP-05 reply has no propertyTimeZone: the stored one stays")
                .isEqualTo("Asia/Ho_Chi_Minh");
        assertThat(statusEvents(order)).extracting(event -> event.path("status").asText() + "/"
                + event.path("returnStatus").asText(null) + "/v" + event.path("reservationVersion").asLong())
                .containsExactly("CONFIRMED/NOT_REQUIRED/v2", "CANCELLED/PENDING/v3");
        assertThat(statusEvents(order).getLast().has("customerEmail")).isFalse();

        int sends = cancels(order).size();
        reply(request, ReplyPayload.ok(cancelled(order, 3, "CANCELLED_BY_CUSTOMER", "PENDING", null))); // duplicate
        Thread.sleep(2_500);
        assertThat(cancels(order)).as("an accepted request is not resent").hasSize(sends);
        assertThat(statusEvents(order)).hasSize(2);
        assertThat(error(cancel(order.customer(), order.bookingId(), "key-d-" + order.id(), null)))
                .isEqualTo("409 BOOKING_NOT_CANCELLABLE");
    }

    // ---------------------------------------------------------------- refusal

    @Test
    void aRefusalLeavesTheReservationAsItWas() throws Exception {
        Order order = confirmedBooking();
        cancel = request -> ReplyPayload.failed(new ReplyError("BOOKING_NOT_CANCELLABLE",
                "Check-in is too close.", false));
        String cancellationId = cancellationId(cancel(order.customer(), order.bookingId(), "key-r-" + order.id(),
                null));
        waitUntil(() -> "REFUSED".equals(cancellationStatus(cancellationId)), "PP-05 refused");

        assertThat(jdbc.queryForObject("SELECT refusal_code FROM booking_cancellation WHERE cancellation_id = ?::uuid",
                String.class, cancellationId)).isEqualTo("BOOKING_NOT_CANCELLABLE");
        assertThat(reservationStatus(order)).isEqualTo("APPROVED");
        assertThat(statusEvents(order)).extracting(event -> event.path("status").asText()).containsExactly("CONFIRMED");
        Thread.sleep(1_000);
        assertThat(cancels(order)).as("a refusal is final").hasSize(1);

        cancel = request -> null;
        String next = cancellationId(cancel(order.customer(), order.bookingId(), "key-s-" + order.id(), null));
        assertThat(next).as("a refused request is closed; a new one may be asked").isNotEqualTo(cancellationId);
    }

    // ---------------------------------------------------------------- lost reply, then CP-01 first

    @Test
    void aLostReplyIsResentWithTheSameRequestUntilCp01SettlesIt() throws Exception {
        Order order = confirmedBooking();
        int[] answered = {0};
        cancel = request -> answered[0]++ == 0
                ? ReplyPayload.failed(new ReplyError("IDEMPOTENCY_CONFLICT", "not a decision", false))
                : null; // then every reply is lost
        String cancellationId = cancellationId(cancel(order.customer(), order.bookingId(), "key-l-" + order.id(),
                null));
        waitUntil(() -> cancels(order).size() >= 4, "D1 resends and a later round");

        List<KafkaEnvelope<JsonNode>> sent = cancels(order);
        assertThat(sent.stream().map(KafkaEnvelope::correlationId).distinct()).hasSize(1);
        assertThat(sent.stream().map(KafkaEnvelope::payload).distinct()).hasSize(1);
        assertThat(sent.stream().map(r -> r.payload().path("cancellationId").asText()).distinct())
                .containsExactly(cancellationId);
        assertThat(sent).extracting(KafkaEnvelope::attempt).startsWith(1, 2, 3, 4);
        assertThat(cancellationStatus(cancellationId)).as("silence is not a refusal").isEqualTo("REQUESTED");
        assertThat(reservationStatus(order)).isEqualTo("APPROVED");

        outcome(order, 3, "CANCELLED_BY_CUSTOMER", "PENDING", null);
        waitUntil(() -> "ACCEPTED".equals(cancellationStatus(cancellationId)), "settled by CP-01");
        assertThat(jdbc.queryForObject("SELECT status FROM partner_request WHERE cancellation_id = ?::uuid",
                String.class, cancellationId)).isEqualTo("REPLIED");
        int sends = cancels(order).size();
        Thread.sleep(1_500);
        assertThat(cancels(order)).as("no resend once settled").hasSize(sends);
    }

    // ---------------------------------------------------------------- PP-side cancellation and the return

    @Test
    void aProviderCancellationAndItsReturnOutcomeProduceOneEventEach() throws Exception {
        Order order = confirmedBooking();
        outcome(order, 3, "CANCELLED_BY_PROVIDER", "PENDING", null);
        waitUntil(() -> statusEvents(order).size() == 2, "cancellation event");
        outcome(order, 3, "CANCELLED_BY_PROVIDER", "PENDING", null); // same version again
        outcome(order, 4, "CANCELLED_BY_PROVIDER", "SUCCEEDED", "RET-2048");
        waitUntil(() -> statusEvents(order).size() == 3, "return event");
        outcome(order, 4, "CANCELLED_BY_PROVIDER", "SUCCEEDED", "RET-2048"); // repeated
        outcome(order, 3, "CANCELLED_BY_PROVIDER", "PENDING", null);         // older
        outcome(order, 5, "CANCELLED_BY_PROVIDER", "SUCCEEDED", "RET-2048"); // newer, nothing changed
        waitUntil(() -> jdbc.queryForObject("SELECT last_pp_outcome_version FROM booking_order WHERE booking_id = "
                + "?::uuid", Long.class, order.id()) == 5, "v5 applied");
        Thread.sleep(500);

        assertThat(statusEvents(order)).extracting(event -> event.path("status").asText() + "/"
                + event.path("returnStatus").asText(null) + "/v" + event.path("reservationVersion").asLong())
                .containsExactly("CONFIRMED/NOT_REQUIRED/v2", "CANCELLED/PENDING/v3", "CANCELLED/SUCCEEDED/v4");
        assertThat(jdbc.queryForMap("SELECT pp_reservation_status, return_payout_status, return_payout_reference "
                + "FROM booking_order WHERE booking_id = ?::uuid", order.id()))
                .containsEntry("pp_reservation_status", "CANCELLED_BY_PROVIDER")
                .containsEntry("return_payout_status", "SUCCEEDED")
                .containsEntry("return_payout_reference", "RET-2048");
        assertThat(error(cancel(order.customer(), order.bookingId(), "key-p-" + order.id(), null)))
                .isEqualTo("409 BOOKING_NOT_CANCELLABLE");

        JsonNode binding = tree(perform(get("/internal/v1/booking-orders/{orderId}/binding", order.id())
                .param("bookingId", order.bookingId())).getContentAsString());
        assertThat(binding).isEqualTo(tree("""
                {"orderId":"%s","bookingId":"%s","customerId":"%s","platformId":"platform-14","providerId":"p-1",
                 "cpPaymentId":"%s","paymentProvider":"PAYPAL","totalAmount":{"amount":4500,"currency":"USD"},
                 "reservationStatus":"CANCELLED_BY_PROVIDER","orderStatus":"BOOKING_ACCEPTED"}"""
                .formatted(order.id(), order.bookingId(), order.customer(), order.paymentId())));
    }

    @Test
    void theBindingIsOnlyForAnAcceptedBookingWithThatBookingId() throws Exception {
        Order order = confirmedBooking();
        Order unpaid = order();
        assertThat(error(perform(get("/internal/v1/booking-orders/{orderId}/binding", order.id())
                .param("bookingId", "res-other")))).isEqualTo("404 BINDING_NOT_FOUND");
        assertThat(error(perform(get("/internal/v1/booking-orders/{orderId}/binding", order.id()))))
                .isEqualTo("404 BINDING_NOT_FOUND");
        assertThat(error(perform(get("/internal/v1/booking-orders/{orderId}/binding", UUID.randomUUID())
                .param("bookingId", order.bookingId())))).isEqualTo("404 BINDING_NOT_FOUND");
        assertThat(error(perform(get("/internal/v1/booking-orders/not-an-order/binding")
                .param("bookingId", order.bookingId())))).isEqualTo("404 BINDING_NOT_FOUND");
        assertThat(error(perform(get("/internal/v1/booking-orders/{orderId}/binding", unpaid.id())
                .param("bookingId", "res-" + unpaid.id())))).isEqualTo("404 BINDING_NOT_FOUND");
    }

    // ---------------------------------------------------------------- HTTP-22 refusals

    @Test
    void onlyAPendingOrApprovedReservationOfTheOwnerCanBeCancelled() throws Exception {
        Order unpaid = order();
        assertThat(error(cancel(unpaid.customer(), "res-" + unpaid.id(), "key-u-" + unpaid.id(), null)))
                .as("no PP booking yet").isEqualTo("404 BOOKING_NOT_FOUND");

        Order completed = confirmedBooking();
        outcome(completed, 3, "COMPLETED", "NOT_REQUIRED", null);
        waitUntil(() -> "COMPLETED".equals(reservationStatus(completed)), "completed");
        String key = "key-k-" + completed.id();
        assertThat(error(cancel(completed.customer(), completed.bookingId(), key, null)))
                .isEqualTo("409 BOOKING_NOT_CANCELLABLE");
        assertThat(error(cancel(completed.customer(), completed.bookingId(), key, null)))
                .as("the refusal replays for its key").isEqualTo("409 BOOKING_NOT_CANCELLABLE");

        Order order = confirmedBooking();
        assertThat(error(cancel(order.customer(), order.bookingId(), null, null))).isEqualTo("400 IDEMPOTENCY_KEY_REQUIRED");
        assertThat(error(cancel(order.customer(), order.bookingId(), "key-x-" + order.id(),
                "{\"reason\":\"" + "x".repeat(501) + "\"}"))).isEqualTo("400 VALIDATION_ERROR");
        MockHttpServletResponse provider = perform(post("/api/v1/bookings/{bookingId}/cancellation", order.bookingId())
                .header("X-User-Id", order.customer()).header("X-User-Role", "PROVIDER")
                .header("Idempotency-Key", "key-y-" + order.id()));
        assertThat(error(provider)).isEqualTo("403 FORBIDDEN");
        assertThat(cancels(order)).isEmpty();
    }

    // ---------------------------------------------------------------- PP stand-in

    private JsonNode accepted(KafkaEnvelope<JsonNode> request) {
        String orderId = request.payload().path("orderId").asText();
        ObjectNode decision = json.createObjectNode().put("orderId", orderId).put("orderDecision", "ACCEPTED")
                .put("bookingId", "res-" + orderId).put("platformId", "platform-14").put("providerId", "p-1")
                .put("branchId", "br-1").put("bookingStatus", "PENDING").put("reservationVersion", 1)
                .put("checkIn", "2027-01-18").put("checkOut", "2027-01-20").putNull("reviewEligibleFrom")
                .put("reviewEligibilityStatus", "NOT_ELIGIBLE").put("propertyTimeZone", "Asia/Ho_Chi_Minh");
        decision.set("payment", mirror(request.payload().path("cpPaymentId").asText(), "NOT_REQUIRED", null));
        decision.putNull("error");
        return decision;
    }

    /** PP-05 reply data (PP v0.6 §4.7): bookingId, reservationVersion, bookingStatus, payment. */
    private JsonNode cancelled(Order order, long version, String status, String returnStatus, String reference) {
        ObjectNode data = json.createObjectNode().put("bookingId", order.bookingId())
                .put("reservationVersion", version).put("bookingStatus", status);
        data.set("payment", mirror(order.paymentId(), returnStatus, reference));
        return data;
    }

    private ObjectNode mirror(String paymentId, String returnStatus, String reference) {
        return json.createObjectNode().put("paymentProvider", "PAYPAL").put("cpPaymentId", paymentId)
                .put("status", "SUCCEEDED").put("captureReference", "CAP-1").putNull("releaseReference")
                .putNull("refundReference").put("returnPayoutReference", reference)
                .put("returnPayoutStatus", returnStatus).putNull("payoutReference");
    }

    private JsonNode quoteReply(KafkaEnvelope<JsonNode> request) {
        ObjectNode reply = ((ObjectNode) request.payload().deepCopy());
        reply.remove("customerId");
        reply.put("quoteId", "q-" + request.payload().path("quoteRequestId").asText());
        reply.put("providerId", "p-1").put("branchId", "br-1").put("membership", "STANDARD").putNull("discountPackageId");
        reply.set("subtotalAmount", money(4500));
        reply.set("discountAmount", money(0));
        reply.set("totalAmount", money(4500));
        reply.put("expiresAt", Instant.now().plus(Duration.ofMinutes(10)).toString());
        reply.put("inventoryHoldStatus", "HELD");
        reply.put("providerName", "Pine House Đà Lạt").put("roomName", "Garden Double");
        return reply;
    }

    private JsonNode money(long amount) {
        return json.createObjectNode().put("amount", amount).put("currency", "USD");
    }

    // ---------------------------------------------------------------- helpers

    record Order(String id, String customer, String paymentId) {
        String bookingId() {
            return "res-" + id;
        }
    }

    /** HTTP-18 then HTTP-19; the order waits for Payment's winner event. */
    private Order order() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(perform(post("/api/v1/booking-quotes").headers(as(customer))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"roomId":"room-%s","checkIn":"2027-01-18","checkOut":"2027-01-20","quantity":1,"adults":2}
                        """.formatted(UUID.randomUUID()))));
        JsonNode checkout = data(perform(post("/api/v1/bookings").headers(as(customer))
                .header("Idempotency-Key", "key-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"quoteId\":\"%s\",\"quoteRequestId\":\"%s\",\"paymentProvider\":\"PAYPAL\"}".formatted(
                        quote.path("quoteId").asText(), quote.path("quoteRequestId").asText()))));
        return new Order(checkout.path("orderId").asText(), customer, checkout.path("cpPaymentId").asText());
    }

    /** A paid order PP accepted (PP-04, v1) and the receptionist approved (CP-01, v2). */
    private Order confirmedBooking() throws Exception {
        Order order = order();
        ObjectNode payload = json.createObjectNode().put("paymentId", order.paymentId()).put("purpose", "BOOKING")
                .put("purposeRefId", order.id()).put("customerId", order.customer()).put("paymentProvider", "PAYPAL")
                .put("paymentStatus", "SUCCEEDED").put("captureReference", "CAP-" + order.id())
                .put("merchantReference", order.id()).put("paidAt", "2027-01-05T03:03:58Z");
        payload.set("amount", money(4500));
        payload.set("gatewayAmount", money(4500));
        kafka.send(PAYMENT_EVENTS, order.id(), codec.encode(KafkaEnvelope.event("payment.attempt.succeeded",
                order.id(), payload))).get(10, TimeUnit.SECONDS);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(jdbc.queryForObject(
                "SELECT status FROM booking_order WHERE booking_id = ?::uuid", String.class, order.id())), "accepted");
        outcome(order, 2, "APPROVED", "NOT_REQUIRED", null);
        waitUntil(() -> "APPROVED".equals(reservationStatus(order)), "approved");
        return order;
    }

    /** CP-01 {@code booking.outcome.changed} with its payment mirror. */
    private void outcome(Order order, long version, String status, String returnStatus, String reference)
            throws Exception {
        ObjectNode payload = json.createObjectNode().put("bookingId", order.bookingId()).put("orderId", order.id())
                .put("customerId", order.customer()).put("platformId", "platform-14").put("providerId", "p-1")
                .put("branchId", "br-1").put("reservationVersion", version).put("status", status)
                .put("reviewEligibilityStatus", "NOT_ELIGIBLE").put("propertyTimeZone", "Asia/Ho_Chi_Minh")
                .put("updatedAt", Instant.now().toString());
        payload.set("payment", mirror(order.paymentId(), returnStatus, reference));
        kafka.send(OUTCOMES, order.bookingId(), codec.encode(KafkaEnvelope.event("booking.outcome.changed",
                order.bookingId(), payload))).get(10, TimeUnit.SECONDS);
    }

    private void reply(KafkaEnvelope<JsonNode> request, ReplyPayload<?> payload) throws Exception {
        kafka.send(REPLIES, request.payload().path("bookingId").asText(), codec.encode(request.reply(
                KafkaOperations.PP_05_CANCEL_BOOKING.replyType(), payload))).get(10, TimeUnit.SECONDS);
    }

    private MockHttpServletResponse cancel(String customer, String bookingId, String key, String body)
            throws Exception {
        MockHttpServletRequestBuilder request = post("/api/v1/bookings/{bookingId}/cancellation", bookingId)
                .headers(as(customer));
        if (key != null) {
            request.header("Idempotency-Key", key);
        }
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return perform(request);
    }

    private String cancellationId(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(202);
        return tree(response.getContentAsString()).path("data").path("cancellationId").asText();
    }

    private String error(MockHttpServletResponse response) throws Exception {
        return response.getStatus() + " " + tree(response.getContentAsString()).path("error").path("code").asText();
    }

    private List<KafkaEnvelope<JsonNode>> cancels(Order order) {
        return pp.stream().filter(r -> r.type().equals(CANCEL))
                .filter(r -> order.bookingId().equals(r.payload().path("bookingId").asText())).toList();
    }

    private List<JsonNode> statusEvents(Order order) {
        return jdbc.queryForList("""
                SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.booking.events'
                    AND envelope->>'type' = 'booking.status.changed' AND envelope->'payload'->>'orderId' = ? ORDER BY id
                """, String.class, order.id()).stream().map(this::tree).map(e -> e.path("payload")).toList();
    }

    private String cancellationStatus(String cancellationId) {
        return jdbc.queryForObject("SELECT status FROM booking_cancellation WHERE cancellation_id = ?::uuid",
                String.class, cancellationId);
    }

    private String reservationStatus(Order order) {
        return jdbc.queryForObject("SELECT pp_reservation_status FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id());
    }

    private static HttpHeaders as(String customer) {
        HttpHeaders headers = new HttpHeaders();
        headers.add("X-User-Id", customer);
        headers.add("X-User-Role", "CUSTOMER");
        return headers;
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult result = mvc.perform(request).andReturn();
        if (result.getRequest().isAsyncStarted()) {
            result.getAsyncResult(30_000);
            result = mvc.perform(asyncDispatch(result)).andReturn();
        }
        return result.getResponse();
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 299);
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8)).path("data");
    }

    private JsonNode tree(String body) {
        try {
            return json.readTree(body);
        } catch (IOException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }

    private static void waitUntil(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Timed out waiting for " + what);
            }
            Thread.sleep(50);
        }
    }

    /** Payment's checkout ({@code /internal/v1/booking-payments}) and Identity ({@code /internal/v1/customers}). */
    static final class Stubs {
        final HttpServer server;
        final ObjectMapper mapper = new ObjectMapper();

        Stubs() {
            try {
                server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/internal/v1/booking-payments", this::payment);
            server.createContext("/internal/v1/customers/", this::contact);
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort();
        }

        private void payment(HttpExchange exchange) throws IOException {
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            send(exchange, 201, """
                    {"cpPaymentId":"%s","paymentProvider":"PAYPAL","paymentStatus":"PAYER_ACTION_REQUIRED",
                     "checkoutUrl":"https://www.sandbox.paypal.com/checkoutnow?token=ORDER-1","expiresAt":"%s"}"""
                    .formatted(UUID.nameUUIDFromBytes(request.path("attemptKey").asText()
                            .getBytes(StandardCharsets.UTF_8)), request.path("payBy").asText()));
        }

        private void contact(HttpExchange exchange) throws IOException {
            String customer = exchange.getRequestURI().getPath().split("/")[4];
            send(exchange, 200, "{\"email\":\"" + customer + "@example.com\"}");
        }

        private static void send(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }
}
