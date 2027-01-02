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
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;

/**
 * M2-20 end to end inside Booking: HTTP-18 over PP-08, HTTP-19 with Idempotency-Key, and PP-10 through the outbox.
 * A Kafka container stands in for Machine 4 and a listener plays PP Booking. A local HTTP server plays the
 * Payment Service endpoint that M2-19 provides.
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
        "cp.messaging.outbox.poll-interval=200ms",
        "cp.booking.release.resend-after=1s",
        "cp.booking.release.max-attempts=2",
        "cp.booking.release.check-interval=250ms",
        "cp.booking.payment.load-balanced=false",
        "cp.booking.payment.timeout=2s"})
class BookingFlowTests {

    /** Fixed "today" (10 Jan 2027, 12:00 in VN) so the 18–20 Jan stays used below never become past dates. */
    @org.springframework.boot.test.context.TestConfiguration
    static class FixedClock {
        @org.springframework.context.annotation.Bean
        @org.springframework.context.annotation.Primary
        java.time.Clock fixedClock() {
            return java.time.Clock.fixed(java.time.Instant.parse("2027-01-10T05:00:00Z"), java.time.ZoneOffset.UTC);
        }
    }

    static final String REQUESTS = KafkaOperations.PP_08_QUOTE.requestTopic();
    static final String REPLIES = KafkaOperations.PP_08_QUOTE.replyTopic();

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @Container
    static final PostgreSQLContainer<?> SHARED_CLUSTER = new PostgreSQLContainer<>("postgres:17-alpine")
            .withCopyFileToContainer(MountableFile.forHostPath(Path.of(System.getProperty("cp.infra.dir",
                    "../../infra"), "postgres", "init-shared.sh"), 0755), "/docker-entrypoint-initdb.d/01-init-shared.sh")
            .withEnv(Map.of("IDENTITY_DB_PASSWORD", "x1", "RATING_DB_PASSWORD", "x2", "MEMBERSHIP_DB_PASSWORD", "x3",
                    "BOOKING_DB_PASSWORD", "booking-test-password", "PAYMENT_DB_PASSWORD", "x5",
                    "NOTIFICATION_DB_PASSWORD", "x6"));

    static final PaymentStub PAYMENT = new PaymentStub();

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("BOOKING_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("BOOKING_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("BOOKING_DB_PASSWORD", () -> "booking-test-password");
        registry.add("cp.booking.payment.base-url", PAYMENT::url);
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG,
                KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(REQUESTS, 3, (short) 1), new NewTopic(REPLIES, 3, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        }
    }

    @AfterAll
    static void stopPayment() {
        PAYMENT.server.stop(0);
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
    /** Every request PP received, with its Kafka key. */
    final List<Received> pp = new CopyOnWriteArrayList<>();
    /** PP's behaviour for the current test: return a ReplyPayload to answer, or null to stay silent. */
    volatile Function<KafkaEnvelope<JsonNode>, ReplyPayload<?>> answer = this::normal;
    KafkaMessageListenerContainer<String, String> partner;

    record Received(String key, KafkaEnvelope<JsonNode> envelope) {
    }

    @BeforeEach
    void startPartner() throws Exception {
        answer = this::normal;
        PAYMENT.reset();
        ContainerProperties properties = new ContainerProperties(REQUESTS);
        properties.setGroupId("pp-booking-" + UUID.randomUUID());
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> {
            KafkaEnvelope<JsonNode> request = codec.decode(record.value());
            pp.add(new Received(record.key(), request));
            ReplyPayload<?> reply = answer.apply(request);
            if (reply != null) {
                String type = request.type().equals(KafkaOperations.PP_08_QUOTE.requestType())
                        ? KafkaOperations.PP_08_QUOTE.replyType() : KafkaOperations.PP_10_RELEASE_QUOTE.replyType();
                kafka.send(REPLIES, record.key(), codec.encode(request.reply(type, reply)));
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

    // ---------------------------------------------------------------- HTTP-18 / PP-08

    @Test
    void quoteHoldsTheRoomsAndKeepsTheBinding() throws Exception {
        String customer = UUID.randomUUID().toString();
        MockHttpServletResponse response = quote(customer, stay("room-a", 1, 2, 0, null));

        assertThat(response.getStatus()).isEqualTo(200);
        JsonNode quote = data(response);
        assertThat(quote.path("holdStatus").asText()).isEqualTo("HELD");
        assertThat(quote.path("membership").asText()).isEqualTo("PREMIUM");
        assertThat(quote.path("subtotalAmount").path("amount").asLong()).isEqualTo(5000);
        assertThat(quote.path("discountAmount").path("amount").asLong()).isEqualTo(500);
        assertThat(quote.path("totalAmount").toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
        assertThat(quote.has("branchId")).as("PP routing data stays inside CP").isFalse();

        String quoteRequestId = quote.path("quoteRequestId").asText();
        Received sent = only(quoteRequestId);
        assertThat(sent.key()).isEqualTo(quoteRequestId);
        assertThat(sent.envelope().type()).isEqualTo("booking.quote.request");
        assertThat(sent.envelope().payload()).isEqualTo(json.readTree("""
                {"quoteRequestId":"%s","customerId":"%s","platformId":"platform-14","roomId":"room-a",
                 "checkIn":"2027-01-18","checkOut":"2027-01-20","quantity":1,"adults":2,"children":0}
                """.formatted(quoteRequestId, customer)));
        assertThat(jdbc.queryForMap("SELECT status, pp_quote_id, pp_branch_id, total_minor FROM booking_quote "
                + "WHERE quote_request_id = ?::uuid", quoteRequestId)).containsEntry("status", "HELD")
                .containsEntry("pp_quote_id", quote.path("quoteId").asText()).containsEntry("pp_branch_id", "br-1")
                .containsEntry("total_minor", 4500L);
        assertThat(jdbc.queryForMap("SELECT request_type, status, attempt_count FROM partner_request "
                + "WHERE quote_request_id = ?::uuid", quoteRequestId)).containsEntry("request_type", "QUOTE_AND_HOLD")
                .containsEntry("status", "REPLIED").containsEntry("attempt_count", 1);
    }

    @Test
    void theSameQuoteRequestReturnsTheSameHoldAndAnotherStayIsRejected() throws Exception {
        String customer = UUID.randomUUID().toString();
        UUID id = UUID.randomUUID();
        JsonNode first = data(quote(customer, stay("room-b", 1, 2, 0, id)));
        JsonNode again = data(quote(customer, stay("room-b", 1, 2, 0, id)));
        assertThat(again.path("quoteId")).isEqualTo(first.path("quoteId"));
        assertThat(again.path("expiresAt")).isEqualTo(first.path("expiresAt"));

        MockHttpServletResponse otherStay = quote(customer, stay("room-b", 1, 3, 0, id));
        MockHttpServletResponse otherCustomer = quote(UUID.randomUUID().toString(), stay("room-b", 1, 2, 0, id));
        assertThat(code(otherStay)).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(otherStay.getStatus()).isEqualTo(409);
        assertThat(code(otherCustomer)).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(pp.stream().filter(r -> id.toString().equals(r.key()))).hasSize(1);
    }

    @Test
    void moreRoomsThanGuestsAndMissingFieldsNeverReachPp() throws Exception {
        String customer = UUID.randomUUID().toString();
        MockHttpServletResponse tooMany = quote(customer, stay("room-c", 3, 1, 1, null));
        assertThat(tooMany.getStatus()).isEqualTo(422);
        assertThat(code(tooMany)).isEqualTo("QUANTITY_EXCEEDS_GUESTS");
        assertThat(body(tooMany).at("/error/fieldErrors/0/field").asText()).isEqualTo("quantity");

        MockHttpServletResponse noRoom = quote(customer, "{\"checkIn\":\"2027-01-18\",\"checkOut\":\"2027-01-20\","
                + "\"quantity\":1,\"adults\":1}");
        assertThat(noRoom.getStatus()).isEqualTo(400);
        assertThat(body(noRoom).at("/error/fieldErrors/0/field").asText()).isEqualTo("roomId");

        MockHttpServletResponse backwards = quote(customer, "{\"roomId\":\"room-c\",\"checkIn\":\"2027-01-20\","
                + "\"checkOut\":\"2027-01-18\",\"quantity\":1,\"adults\":1}");
        assertThat(body(backwards).at("/error/fieldErrors/0/field").asText()).isEqualTo("checkOut");
        MockHttpServletResponse past = quote(customer, "{\"roomId\":\"room-c\",\"checkIn\":\"2027-01-09\","
                + "\"checkOut\":\"2027-01-11\",\"quantity\":1,\"adults\":1}");
        assertThat(past.getStatus()).isEqualTo(422);
        assertThat(code(past)).isEqualTo("VALIDATION_ERROR");
        assertThat(body(past).at("/error/fieldErrors/0/field").asText()).isEqualTo("checkIn");
        MockHttpServletResponse longStay = quote(customer, "{\"roomId\":\"room-c\",\"checkIn\":\"2027-01-18\","
                + "\"checkOut\":\"2027-02-18\",\"quantity\":1,\"adults\":1}");
        assertThat(longStay.getStatus()).isEqualTo(422);
        assertThat(body(longStay).at("/error/fieldErrors/0/field").asText()).isEqualTo("checkOut");
        MockHttpServletResponse fraction = quote(customer, "{\"roomId\":\"room-c\",\"checkIn\":\"2027-01-18\","
                + "\"checkOut\":\"2027-01-20\",\"quantity\":1.5,\"adults\":2}");
        assertThat(fraction.getStatus()).isEqualTo(400);
        Thread.sleep(300);
        assertThat(pp).noneMatch(r -> "room-c".equals(r.envelope().payload().path("roomId").asText()));
    }

    @Test
    void ppRejectionsUseTheContractCodesAndAreReplayedWithoutPp() throws Exception {
        String customer = UUID.randomUUID().toString();
        answer = request -> ReplyPayload.failed(new ReplyError(request.payload().path("roomId").asText()
                .equals("room-full") ? "ROOM_NOT_AVAILABLE" : "GUESTS_EXCEED_CAPACITY", "no", false));
        UUID full = UUID.randomUUID();
        MockHttpServletResponse unavailable = quote(customer, stay("room-full", 1, 2, 0, full));
        assertThat(unavailable.getStatus()).isEqualTo(409);
        assertThat(code(unavailable)).isEqualTo("QUOTE_NOT_AVAILABLE");
        MockHttpServletResponse small = quote(customer, stay("room-small", 1, 4, 0, null));
        assertThat(small.getStatus()).isEqualTo(422);
        assertThat(code(small)).isEqualTo("GUESTS_EXCEED_CAPACITY");

        assertThat(code(quote(customer, stay("room-full", 1, 2, 0, full)))).isEqualTo("QUOTE_NOT_AVAILABLE");
        assertThat(pp.stream().filter(r -> full.toString().equals(r.key()))).hasSize(1);
        assertThat(jdbc.queryForObject("SELECT status || ':' || error_code FROM booking_quote "
                + "WHERE quote_request_id = ?", String.class, full)).isEqualTo("UNAVAILABLE:ROOM_NOT_AVAILABLE");
    }

    @Test
    void anUnconfirmedOutcomeIsRetryableAndTheSameIdSettlesIt() throws Exception {
        String customer = UUID.randomUUID().toString();
        UUID id = UUID.randomUUID();
        answer = request -> null;
        MockHttpServletResponse silent = quote(customer, stay("room-d", 1, 2, 0, id));
        assertThat(silent.getStatus()).isEqualTo(503);
        assertThat(silent.getHeader("Retry-After")).isEqualTo("10");
        assertThat(body(silent).at("/error/retryable").asBoolean()).isTrue();
        assertThat(jdbc.queryForObject("SELECT status FROM booking_quote WHERE quote_request_id = ?", String.class, id))
                .isEqualTo("UNKNOWN");
        assertThat(jdbc.queryForObject("SELECT status || ':' || last_error || ':' || attempt_count FROM partner_request "
                + "WHERE quote_request_id = ?", String.class, id)).isEqualTo("FAILED:NO_REPLY:2");

        answer = request -> ReplyPayload.failed(new ReplyError("TEMPORARILY_UNAVAILABLE", "busy", true));
        MockHttpServletResponse busy = quote(customer, stay("room-d", 1, 2, 0, id));
        assertThat(busy.getStatus()).isEqualTo(503);
        assertThat(code(busy)).isEqualTo("QUOTE_TEMPORARILY_UNAVAILABLE");

        answer = this::normal;
        MockHttpServletResponse settled = quote(customer, stay("room-d", 1, 2, 0, id));
        assertThat(settled.getStatus()).isEqualTo(200);
        assertThat(pp.stream().filter(r -> id.toString().equals(r.key()))
                .map(r -> r.envelope().payload().path("quoteRequestId").asText()).distinct())
                .as("every retry reuses the quoteRequestId").containsExactly(id.toString());
    }

    @Test
    void aReplyThatDoesNotMatchTheRequestIsNotTrusted() throws Exception {
        answer = request -> {
            ObjectNode reply = (ObjectNode) quoteReply(request);
            ((ObjectNode) reply.get("totalAmount")).put("amount", 4400); // subtotal - discount != total
            return ReplyPayload.ok(reply);
        };
        MockHttpServletResponse response = quote(UUID.randomUUID().toString(), stay("room-e", 1, 2, 0, null));
        assertThat(response.getStatus()).isEqualTo(502);
        assertThat(code(response)).isEqualTo("INVALID_PARTNER_RESPONSE");
    }

    // ---------------------------------------------------------------- HTTP-19

    @Test
    void oneKeyCreatesOneOrderAndOneCheckout() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-f", 1, 2, 0, null)));
        String order = order(quote, "PAYPAL");

        MockHttpServletResponse created = book(customer, "key-order-0001", order);
        assertThat(created.getStatus()).isEqualTo(202);
        JsonNode checkout = data(created);
        assertThat(checkout.path("orderStatus").asText()).isEqualTo("PAYMENT_PENDING");
        assertThat(checkout.path("paymentStatus").asText()).isEqualTo("PAYER_ACTION_REQUIRED");
        assertThat(checkout.path("paymentProvider").asText()).isEqualTo("PAYPAL");
        assertThat(checkout.path("quoteId")).isEqualTo(quote.path("quoteId"));
        assertThat(checkout.path("checkoutUrl").asText()).startsWith("https://www.sandbox.paypal.com/");

        String orderId = checkout.path("orderId").asText();
        String path = "/api/v1/bookings/" + orderId;
        JsonNode detail = data(perform(get(path).headers(as(customer))));
        assertThat(detail.path("orderStatus").asText()).isEqualTo("PAYMENT_PENDING");
        assertThat(detail.path("paymentId")).isEqualTo(checkout.path("cpPaymentId"));
        assertThat(detail.hasNonNull("reservationStatus")).isFalse();
        assertThat(detail.hasNonNull("cancellationStatus")).isFalse();
        assertThat(detail.hasNonNull("refusalCode")).isFalse();
        assertThat(detail.hasNonNull("customerReturnStatus")).isFalse();
        assertThat(detail.has("customerId")).isFalse();
        assertThat(perform(get(path).headers(as(UUID.randomUUID().toString()))).getStatus()).isEqualTo(404);
        assertThat(perform(get(path)).getStatus()).isEqualTo(401);
        JsonNode payment = PAYMENT.requests.getFirst();
        assertThat(payment.path("orderId").asText()).isEqualTo(orderId);
        assertThat(payment.path("customerId").asText()).isEqualTo(customer);
        assertThat(payment.path("attemptKey").asText()).isEqualTo("booking-" + orderId + "-attempt-1");
        assertThat(payment.path("amount").toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
        assertThat(payment.path("purpose").asText()).isEqualTo("BOOKING");
        assertThat(payment.path("payBy").asText()).isEqualTo(quote.path("expiresAt").asText());
        // M2-41: the stay facts Payment needs to choose escrow, fixed per order.
        assertThat(payment.path("platformCode").asText()).isEqualTo("platform-14");
        assertThat(payment.path("providerId").asText()).isEqualTo("p-1");
        assertThat(payment.path("checkIn").asText()).isEqualTo("2027-01-18");
        assertThat(jdbc.queryForMap("SELECT status, fulfilment_route, platform_code, payment_id::text AS payment "
                + "FROM booking_order WHERE booking_id = ?::uuid", orderId)).containsEntry("status", "PAYMENT_PENDING")
                .containsEntry("fulfilment_route", "SQUAD_PP").containsEntry("platform_code", "platform-14")
                .containsEntry("payment", checkout.path("cpPaymentId").asText());
        assertThat(jdbc.queryForList("SELECT to_status FROM booking_status_history WHERE booking_id = ?::uuid",
                String.class, orderId)).containsExactly("PAYMENT_PENDING");

        MockHttpServletResponse replay = book(customer, "key-order-0001", order);
        assertThat(replay.getStatus()).isEqualTo(202);
        assertThat(body(replay)).isEqualTo(body(created));
        assertThat(PAYMENT.requests).as("a replay opens no second checkout").hasSize(1);

        String changed = order(quote, "PAYPAL").replace(quote.path("quoteRequestId").asText(),
                UUID.randomUUID().toString());
        MockHttpServletResponse conflict = book(customer, "key-order-0001", changed);
        assertThat(conflict.getStatus()).isEqualTo(409);
        assertThat(code(conflict)).isEqualTo("IDEMPOTENCY_CONFLICT");

        MockHttpServletResponse secondKey = book(customer, "key-order-0002", order);
        assertThat(secondKey.getStatus()).isEqualTo(409);
        assertThat(code(secondKey)).isEqualTo("QUOTE_ALREADY_ORDERED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_order WHERE pp_quote_id = ?", Integer.class,
                quote.path("quoteId").asText())).isEqualTo(1);
    }

    @Test
    @Transactional
    void orderDetailsReadTheLatestCancellationAndItsRefusalTogether() throws Exception {
        // Model the M2-40 columns on this connection only, even before its migration lands.
        UUID customer = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        jdbc.execute("CREATE TEMP TABLE booking_order ON COMMIT DROP AS SELECT * FROM public.booking_order WITH NO DATA");
        jdbc.execute("ALTER TABLE pg_temp.booking_order ADD COLUMN IF NOT EXISTS return_payout_status text");
        jdbc.execute("""
                CREATE TEMP TABLE booking_cancellation (
                    cancellation_id uuid DEFAULT gen_random_uuid(), order_id uuid, customer_id uuid,
                    status text, refusal_code text, created_at timestamptz
                ) ON COMMIT DROP
                """);
        jdbc.update("""
                INSERT INTO booking_order (booking_id, customer_id, status, room_quantity, adult_count, child_count,
                    pp_reservation_status, return_payout_status)
                VALUES (?, ?, 'BOOKING_ACCEPTED', 1, 2, 0, 'APPROVED', 'NOT_REQUIRED')
                """, order, customer);
        jdbc.update("""
                INSERT INTO booking_cancellation (order_id, customer_id, status, refusal_code, created_at)
                VALUES (?, ?, 'REFUSED', 'BOOKING_NOT_FOUND', now() - interval '1 day'),
                       (?, ?, 'REQUESTED', null, now())
                """, order, customer, order, customer);
        String path = "/api/v1/bookings/" + order;
        JsonNode pending = data(perform(get(path).headers(as(customer.toString()))));
        assertThat(pending.path("cancellationStatus").asText()).isEqualTo("REQUESTED");
        assertThat(pending.hasNonNull("refusalCode")).isFalse();

        jdbc.update("""
                UPDATE booking_cancellation SET status = 'REFUSED', refusal_code = 'BOOKING_NOT_CANCELLABLE'
                WHERE order_id = ? AND status = 'REQUESTED'
                """, order);
        JsonNode refused = data(perform(get(path).headers(as(customer.toString()))));
        assertThat(refused.path("cancellationStatus").asText()).isEqualTo("REFUSED");
        assertThat(refused.path("refusalCode").asText()).isEqualTo("BOOKING_NOT_CANCELLABLE");
        assertThat(refused.path("reservationStatus").asText()).isEqualTo("APPROVED");
        assertThat(refused.path("customerReturnStatus").asText()).isEqualTo("NOT_REQUIRED");
        assertThat(perform(get(path).headers(as(UUID.randomUUID().toString()))).getStatus()).isEqualTo(404);
    }

    @Test
    void theKeyAndProviderAreRequired() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-g", 1, 2, 0, null)));
        MockHttpServletResponse noKey = perform(post("/api/v1/bookings").headers(as(customer))
                .contentType(MediaType.APPLICATION_JSON).content(order(quote, "PAYPAL")));
        assertThat(noKey.getStatus()).isEqualTo(400);
        assertThat(code(noKey)).isEqualTo("IDEMPOTENCY_KEY_REQUIRED");
        MockHttpServletResponse vnpay = book(customer, "key-vnpay-0001", order(quote, "VNPAY"));
        assertThat(vnpay.getStatus()).isEqualTo(422);
        assertThat(code(vnpay)).isEqualTo("PAYMENT_PROVIDER_NOT_SUPPORTED");
        assertThat(PAYMENT.requests).isEmpty();
    }

    @Test
    void aPaymentOutageKeepsTheOrderAndTheSameKeyResumesIt() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-h", 1, 2, 0, null)));
        String order = order(quote, "PAYPAL");
        PAYMENT.status = 503;

        MockHttpServletResponse outage = book(customer, "key-outage-001", order);
        assertThat(outage.getStatus()).isEqualTo(503);
        assertThat(outage.getHeader("Retry-After")).isEqualTo("10");
        assertThat(code(outage)).isEqualTo("PAYMENT_TEMPORARILY_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM booking_order WHERE pp_quote_id = ?", Integer.class,
                quote.path("quoteId").asText())).isEqualTo(1);
        Thread.sleep(600);
        assertThat(pp).as("a failed checkout attempt never releases the hold")
                .noneMatch(r -> r.envelope().type().equals("booking.quote.release.request")
                        && r.key().equals(quote.path("quoteId").asText()));

        PAYMENT.status = 201;
        MockHttpServletResponse resumed = book(customer, "key-outage-001", order);
        assertThat(resumed.getStatus()).isEqualTo(202);
        assertThat(PAYMENT.requests).extracting(r -> r.path("attemptKey").asText()).hasSize(2).containsOnly(
                PAYMENT.requests.getFirst().path("attemptKey").asText());
        assertThat(PAYMENT.requests).extracting(r -> r.path("orderId").asText()).containsOnly(
                data(resumed).path("orderId").asText());
    }

    @Test
    void aPaymentRefusalClosesTheOrderAndReleasesTheHold() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-h2", 1, 2, 0, null)));
        String quoteId = quote.path("quoteId").asText();
        PAYMENT.status = 422;
        PAYMENT.body = "{\"error\":{\"code\":\"PAYMENT_PROVIDER_REJECTED\",\"message\":\"PayPal refused the order.\"}}";

        MockHttpServletResponse refused = book(customer, "key-refused-01", order(quote, "PAYPAL"));
        assertThat(refused.getStatus()).isEqualTo(422);
        assertThat(code(refused)).isEqualTo("PAYMENT_PROVIDER_REJECTED");
        assertThat(jdbc.queryForObject("SELECT close_reason FROM booking_order WHERE pp_quote_id = ?", String.class,
                quoteId)).isEqualTo("PAYMENT_PROVIDER_REJECTED");

        waitUntil(() -> status(quoteId).equals("RELEASED"), "hold released");
        Received release = pp.stream().filter(r -> r.key().equals(quoteId)).findFirst().orElseThrow();
        assertThat(release.envelope().payload().path("reasonCode").asText()).isEqualTo("ORDER_CLOSED_NO_PAYMENT");

        assertThat(body(book(customer, "key-refused-01", order(quote, "PAYPAL"))))
                .as("the refusal is replayed for the key").isEqualTo(body(refused));
        assertThat(PAYMENT.requests).hasSize(1);
        MockHttpServletResponse again = perform(post("/api/v1/booking-quotes/" + quoteId + "/release")
                .headers(as(customer)));
        assertThat(again.getStatus()).as("a closed order no longer blocks the release route").isEqualTo(202);
        assertThat(data(again).path("holdStatus").asText()).isEqualTo("RELEASED");
        MockHttpServletResponse newKey = book(customer, "key-refused-02", order(quote, "PAYPAL"));
        assertThat(code(newKey)).as("the customer requests a new quote").isEqualTo("QUOTE_EXPIRED");
    }

    @Test
    void anUnusablePaymentReplyIsNotStoredAndTheSameKeyResumes() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-h3", 1, 2, 0, null)));
        String order = order(quote, "PAYPAL");
        PAYMENT.body = """
                {"cpPaymentId":"%s","paymentProvider":"PAYPAL","paymentStatus":"PAYER_ACTION_REQUIRED",
                 "checkoutUrl":"http://www.sandbox.paypal.com/checkoutnow?token=ORDER-1"}""".formatted(UUID.randomUUID());

        MockHttpServletResponse unusable = book(customer, "key-unusable-01", order);
        assertThat(unusable.getStatus()).isEqualTo(503);
        assertThat(code(unusable)).isEqualTo("PAYMENT_TEMPORARILY_UNAVAILABLE");
        assertThat(jdbc.queryForObject("SELECT closed_at IS NULL FROM booking_order WHERE pp_quote_id = ?",
                Boolean.class, quote.path("quoteId").asText())).isTrue();

        PAYMENT.status = 409;
        PAYMENT.body = "{\"error\":{\"code\":\"PAYMENT_ATTEMPT_IN_PROGRESS\",\"message\":\"Open.\"}}";
        assertThat(book(customer, "key-unusable-01", order).getStatus())
                .as("an open attempt is not a refusal").isEqualTo(503);

        PAYMENT.reset();
        MockHttpServletResponse resumed = book(customer, "key-unusable-01", order);
        assertThat(resumed.getStatus()).isEqualTo(202);
        assertThat(PAYMENT.requests).extracting(r -> r.path("attemptKey").asText()).hasSize(1);
        assertThat(pp).noneMatch(r -> r.envelope().type().equals("booking.quote.release.request")
                && r.key().equals(quote.path("quoteId").asText()));
    }

    @Test
    void paymentReadsTheStoredQuoteAmountOnlyForItsCustomer() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-p", 1, 2, 0, null)));
        String quoteId = quote.path("quoteId").asText();

        MockHttpServletResponse read = perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .get("/internal/v1/booking-quotes/" + quoteId).param("customerId", customer));
        assertThat(read.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(read.getContentAsString());
        assertThat(body.path("holdStatus").asText()).isEqualTo("HELD");
        assertThat(body.path("totalAmount")).isEqualTo(quote.path("totalAmount"));
        assertThat(body.path("expiresAt").asText()).isEqualTo(quote.path("expiresAt").asText());

        assertThat(perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-quotes/" + quoteId).param("customerId", UUID.randomUUID().toString()))
                .getStatus()).isEqualTo(404);
        assertThat(perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-quotes/no-such-quote").param("customerId", customer))
                .getStatus()).isEqualTo(404);
    }

    @Test
    void paymentReadsAnOrderForARetryOnlyForItsCustomer() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-r1", 1, 2, 0, null)));
        String orderId = data(book(customer, "key-retry-0001", order(quote, "PAYPAL"))).path("orderId").asText();

        MockHttpServletResponse read = perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-orders/" + orderId).param("customerId", customer));
        assertThat(read.getStatus()).isEqualTo(200);
        JsonNode body = json.readTree(read.getContentAsString());
        assertThat(body.path("orderId").asText()).isEqualTo(orderId);
        assertThat(body.path("quoteId")).isEqualTo(quote.path("quoteId"));
        assertThat(body.path("status").asText()).isEqualTo("PAYMENT_PENDING");
        assertThat(body.path("closed").asBoolean()).isFalse();
        assertThat(body.path("holdStatus").asText()).isEqualTo("HELD");
        assertThat(body.path("expiresAt").asText()).isEqualTo(quote.path("expiresAt").asText());
        assertThat(body.path("totalAmount")).isEqualTo(quote.path("totalAmount"));
        assertThat(body.path("paymentProvider").asText()).isEqualTo("PAYPAL");
        assertThat(body.path("platformCode").asText()).isEqualTo("platform-14");
        assertThat(body.path("providerId").asText()).isEqualTo("p-1");
        assertThat(body.path("checkIn").asText()).isEqualTo("2027-01-18");

        assertThat(perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-orders/" + orderId).param("customerId", UUID.randomUUID().toString()))
                .getStatus()).isEqualTo(404);
        assertThat(perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-orders/" + UUID.randomUUID()).param("customerId", customer))
                .getStatus()).isEqualTo(404);

        // Decision B1: Payment refused the first checkout, so the order is closed and its hold released.
        JsonNode refusedQuote = data(quote(customer, stay("room-r2", 1, 2, 0, null)));
        PAYMENT.status = 422;
        PAYMENT.body = "{\"error\":{\"code\":\"PAYMENT_PROVIDER_REJECTED\",\"message\":\"PayPal refused.\"}}";
        book(customer, "key-retry-0002", order(refusedQuote, "PAYPAL"));
        String closedId = jdbc.queryForObject("SELECT booking_id::text FROM booking_order WHERE pp_quote_id = ?",
                String.class, refusedQuote.path("quoteId").asText());
        JsonNode closed = json.readTree(perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .get("/internal/v1/booking-orders/" + closedId).param("customerId", customer)).getContentAsString());
        assertThat(closed.path("closed").asBoolean()).isTrue();
        assertThat(closed.path("status").asText()).isEqualTo("PAYMENT_PENDING");
    }

    @Test
    void anExpiredOrForeignQuoteCannotBeOrdered() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-i", 1, 2, 0, null)));
        MockHttpServletResponse foreign = book(UUID.randomUUID().toString(), "key-foreign-01", order(quote, "PAYPAL"));
        assertThat(foreign.getStatus()).isEqualTo(404);
        assertThat(code(foreign)).isEqualTo("QUOTE_NOT_FOUND");

        jdbc.update("UPDATE booking_quote SET expires_at = now() + interval '10 seconds' WHERE pp_quote_id = ?",
                quote.path("quoteId").asText());
        MockHttpServletResponse expired = book(customer, "key-expired-01", order(quote, "PAYPAL"));
        assertThat(expired.getStatus()).isEqualTo(409);
        assertThat(code(expired)).isEqualTo("QUOTE_EXPIRED");
        assertThat(body(book(customer, "key-expired-01", order(quote, "PAYPAL"))))
                .as("the stored refusal is replayed").isEqualTo(body(expired));
        assertThat(PAYMENT.requests).isEmpty();
    }

    @Test
    void aTotalBelowThePaypalMinimumClosesTheCheckoutAndReleasesTheHold() throws Exception {
        answer = request -> {
            if (request.type().equals("booking.quote.release.request")) {
                return normal(request);
            }
            ObjectNode reply = (ObjectNode) quoteReply(request);
            reply.set("subtotalAmount", money(50));
            reply.set("discountAmount", money(0));
            reply.set("totalAmount", money(50));
            return ReplyPayload.ok(reply);
        };
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-j", 1, 1, 0, null)));
        MockHttpServletResponse refused = book(customer, "key-minimum-01", order(quote, "PAYPAL"));
        assertThat(refused.getStatus()).isEqualTo(422);
        assertThat(code(refused)).isEqualTo("AMOUNT_BELOW_MINIMUM");

        String quoteId = quote.path("quoteId").asText();
        waitUntil(() -> status(quoteId).equals("RELEASED"), "hold released");
        Received release = pp.stream().filter(r -> r.key().equals(quoteId)).findFirst().orElseThrow();
        assertThat(release.envelope().payload().path("reasonCode").asText()).isEqualTo("ORDER_CLOSED_NO_PAYMENT");
        assertThat(PAYMENT.requests).isEmpty();
    }

    // ---------------------------------------------------------------- PP-10

    @Test
    void abandoningAQuoteReleasesTheHoldThroughTheOutbox() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-k", 1, 2, 0, null)));
        String quoteId = quote.path("quoteId").asText();

        MockHttpServletResponse release = perform(post("/api/v1/booking-quotes/" + quoteId + "/release")
                .headers(as(customer)));
        assertThat(release.getStatus()).isEqualTo(202);
        assertThat(data(release).path("holdStatus").asText()).isEqualTo("RELEASE_REQUESTED");

        waitUntil(() -> status(quoteId).equals("RELEASED"), "hold released");
        Received sent = pp.stream().filter(r -> r.key().equals(quoteId)).findFirst().orElseThrow();
        assertThat(sent.envelope().type()).isEqualTo("booking.quote.release.request");
        assertThat(sent.envelope().payload()).isEqualTo(json.readTree("""
                {"quoteId":"%s","quoteRequestId":"%s","customerId":"%s","reasonCode":"CUSTOMER_ABANDONED",
                 "idempotencyKey":"cp-release-%s"}""".formatted(quoteId, quote.path("quoteRequestId").asText(),
                customer, quote.path("quoteRequestId").asText())));
        assertThat(jdbc.queryForObject("SELECT status FROM partner_request WHERE correlation_id = ?::uuid",
                String.class, sent.envelope().correlationId())).isEqualTo("REPLIED");

        MockHttpServletResponse again = perform(post("/api/v1/booking-quotes/" + quoteId + "/release")
                .headers(as(customer)));
        assertThat(data(again).path("holdStatus").asText()).isEqualTo("RELEASED");
        assertThat(perform(post("/api/v1/booking-quotes/" + quoteId + "/release")
                .headers(as(UUID.randomUUID().toString()))).getStatus()).isEqualTo(404);
    }

    @Test
    void aQuoteWithAnOrderIsNotReleasedHere() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-l", 1, 2, 0, null)));
        assertThat(book(customer, "key-ordered-01", order(quote, "PAYPAL")).getStatus()).isEqualTo(202);
        MockHttpServletResponse release = perform(post("/api/v1/booking-quotes/" + quote.path("quoteId").asText()
                + "/release").headers(as(customer)));
        assertThat(release.getStatus()).isEqualTo(409);
        assertThat(code(release)).isEqualTo("ORDER_IN_PROGRESS");
    }

    @Test
    void anUnansweredReleaseIsResentWithTheSameCorrelationThenGivenUp() throws Exception {
        String customer = UUID.randomUUID().toString();
        JsonNode quote = data(quote(customer, stay("room-m", 1, 2, 0, null)));
        String quoteId = quote.path("quoteId").asText();
        answer = request -> null;
        perform(post("/api/v1/booking-quotes/" + quoteId + "/release").headers(as(customer)));

        waitUntil(() -> "FAILED".equals(jdbc.queryForObject("SELECT status FROM partner_request WHERE "
                + "request_type = 'RELEASE_HOLD' AND quote_request_id = ?::uuid", String.class,
                quote.path("quoteRequestId").asText())), "release given up");
        List<KafkaEnvelope<JsonNode>> attempts = pp.stream().filter(r -> r.key().equals(quoteId))
                .map(Received::envelope).toList();
        assertThat(attempts).extracting(KafkaEnvelope::attempt).containsExactly(1, 2);
        assertThat(attempts).extracting(KafkaEnvelope::correlationId).containsOnly(attempts.getFirst().correlationId());
        assertThat(attempts).extracting(KafkaEnvelope::messageId).doesNotHaveDuplicates();
        assertThat(attempts.get(1).payload()).isEqualTo(attempts.getFirst().payload());
    }

    // ---------------------------------------------------------------- identity

    @Test
    void onlyAVerifiedCustomerCanQuoteOrBook() throws Exception {
        MockHttpServletResponse anonymous = perform(post("/api/v1/booking-quotes")
                .contentType(MediaType.APPLICATION_JSON).content(stay("room-n", 1, 2, 0, null)));
        assertThat(anonymous.getStatus()).isEqualTo(401);
        MockHttpServletResponse admin = perform(post("/api/v1/bookings").header("X-User-Id", UUID.randomUUID())
                .header("X-User-Role", "ADMIN").header("Idempotency-Key", "key-admin-0001")
                .contentType(MediaType.APPLICATION_JSON).content("{}"));
        assertThat(admin.getStatus()).isEqualTo(403);
        assertThat(pp).noneMatch(r -> "room-n".equals(r.envelope().payload().path("roomId").asText()));
    }

    // ---------------------------------------------------------------- PP stand-in and helpers

    private ReplyPayload<?> normal(KafkaEnvelope<JsonNode> request) {
        if (request.type().equals(KafkaOperations.PP_10_RELEASE_QUOTE.requestType())) {
            return ReplyPayload.ok(Map.of("quoteId", request.payload().path("quoteId").asText(),
                    "holdStatus", "RELEASED"));
        }
        return ReplyPayload.ok(quoteReply(request));
    }

    private JsonNode quoteReply(KafkaEnvelope<JsonNode> request) {
        ObjectNode reply = ((ObjectNode) request.payload().deepCopy());
        reply.remove("customerId");
        reply.put("quoteId", "q-" + request.payload().path("quoteRequestId").asText());
        reply.put("providerId", "p-1");
        reply.put("branchId", "br-1");
        reply.put("membership", "PREMIUM");
        reply.put("discountPackageId", "d-1");
        reply.set("subtotalAmount", money(5000));
        reply.set("discountAmount", money(500));
        reply.set("totalAmount", money(4500));
        reply.put("expiresAt", Instant.now().plus(Duration.ofMinutes(10)).toString());
        reply.put("inventoryHoldStatus", "HELD");
        return reply;
    }

    private JsonNode money(long amount) {
        return json.createObjectNode().put("amount", amount).put("currency", "USD");
    }

    private String status(String quoteId) {
        return jdbc.queryForObject("SELECT status FROM booking_quote WHERE pp_quote_id = ?", String.class, quoteId);
    }

    private Received only(String key) {
        List<Received> matches = pp.stream().filter(r -> key.equals(r.key())).toList();
        assertThat(matches).hasSize(1);
        return matches.getFirst();
    }

    private static String stay(String room, int quantity, int adults, int children, UUID quoteRequestId) {
        return """
                {%s"roomId":"%s","checkIn":"2027-01-18","checkOut":"2027-01-20","quantity":%d,"adults":%d,"children":%d}
                """.formatted(quoteRequestId == null ? "" : "\"quoteRequestId\":\"" + quoteRequestId + "\",", room,
                quantity, adults, children);
    }

    private static String order(JsonNode quote, String provider) {
        return "{\"quoteId\":\"%s\",\"quoteRequestId\":\"%s\",\"paymentProvider\":\"%s\"}".formatted(
                quote.path("quoteId").asText(), quote.path("quoteRequestId").asText(), provider);
    }

    private static org.springframework.http.HttpHeaders as(String customer) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
        headers.add("X-User-Id", customer);
        headers.add("X-User-Role", "CUSTOMER");
        return headers;
    }

    private MockHttpServletResponse quote(String customer, String body) throws Exception {
        return perform(post("/api/v1/booking-quotes").headers(as(customer)).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    private MockHttpServletResponse book(String customer, String key, String body) throws Exception {
        return perform(post("/api/v1/bookings").headers(as(customer)).header("Idempotency-Key", key)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private MockHttpServletResponse perform(MockHttpServletRequestBuilder request) throws Exception {
        MvcResult result = mvc.perform(request).andReturn();
        if (result.getRequest().isAsyncStarted()) {
            result.getAsyncResult(30_000);
            result = mvc.perform(asyncDispatch(result)).andReturn();
        }
        return result.getResponse();
    }

    private JsonNode body(MockHttpServletResponse response) throws Exception {
        return json.readTree(response.getContentAsString(StandardCharsets.UTF_8));
    }

    private JsonNode data(MockHttpServletResponse response) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isBetween(200, 299);
        return body(response).path("data");
    }

    private String code(MockHttpServletResponse response) throws Exception {
        return body(response).at("/error/code").asText();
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

    /** Stands in for Payment Service {@code POST /internal/v1/booking-payments} (M2-19). */
    static final class PaymentStub {
        final HttpServer server;
        final List<JsonNode> requests = new CopyOnWriteArrayList<>();
        volatile int status = 201;
        /** When set, sent as the body instead of a valid checkout (with {@link #status}). */
        volatile String body;

        PaymentStub() {
            try {
                server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            ObjectMapper mapper = new ObjectMapper();
            server.createContext("/internal/v1/booking-payments", exchange -> {
                JsonNode request = mapper.readTree(exchange.getRequestBody());
                requests.add(request);
                String answer = body != null ? body : status >= 500 ? "{\"error\":{\"code\":\"UNAVAILABLE\"}}" : """
                        {"cpPaymentId":"%s","paymentProvider":"PAYPAL","paymentStatus":"PAYER_ACTION_REQUIRED",
                         "checkoutUrl":"https://www.sandbox.paypal.com/checkoutnow?token=ORDER-1",
                         "expiresAt":"%s"}""".formatted(UUID.nameUUIDFromBytes(
                        request.path("attemptKey").asText().getBytes(StandardCharsets.UTF_8)),
                        request.path("payBy").asText());
                byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort();
        }

        void reset() {
            requests.clear();
            status = 201;
            body = null;
        }
    }
}
