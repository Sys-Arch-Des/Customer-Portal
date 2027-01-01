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
import java.util.Queue;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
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

import vn.rmit.roomscanner.cp.booking.service.CompensationService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;

/**
 * M2-30 end to end inside Booking: Payment's winner event → PP-04 → decision, PP-06b reconciliation, CP-01 snapshots,
 * the CP-internal booking events and the one refund after a definitive rejection. A Kafka container stands in for
 * Machine 4 and a listener plays PP Booking; local HTTP servers play Payment (M2-19) and Identity.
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
        "cp.booking.submission.resend-after=600ms",
        "cp.booking.submission.max-attempts=2",
        "cp.booking.submission.identity-retry=300ms",
        "cp.booking.submission.reconcile-backoff=400ms",
        "cp.booking.submission.check-interval=100ms",
        "cp.booking.compensation.backoff=200ms",
        "cp.booking.compensation.check-interval=100ms"})
class PaidBookingFlowTests {

    static final String REQUESTS = KafkaOperations.PP_08_QUOTE.requestTopic();
    static final String REPLIES = KafkaOperations.PP_08_QUOTE.replyTopic();
    static final String OUTCOMES = KafkaOperations.CP_01_BOOKING_OUTCOME.topic();
    static final String PAYMENT_EVENTS = "rs.cp.payment.events";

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
                            new NewTopic("rs.cp.rating.events", 3, (short) 1),
                            new NewTopic("rs.cp.booking.events", 3, (short) 1)))
                    .all().get(30, TimeUnit.SECONDS);
        }
    }

    @AfterAll
    static void stopStubs() {
        STUBS.server.stop(0);
    }

    @Autowired
    CompensationService compensation;
    @Autowired
    MockMvc mvc;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    KafkaTemplate<String, String> kafka;
    @Autowired
    EnvelopeCodec codec;
    @Autowired
    org.springframework.kafka.config.KafkaListenerEndpointRegistry listeners;

    final ObjectMapper json = new ObjectMapper();
    final List<KafkaEnvelope<JsonNode>> pp = new CopyOnWriteArrayList<>();
    /** PP's answer to PP-04 and PP-06b for the current test; null stays silent. */
    volatile Function<KafkaEnvelope<JsonNode>, ReplyPayload<?>> decide = this::accept;
    /** PP-08 quotes in this currency: USD 50.00 − 5.00 = 45.00, or VND 1,270,000 − 127,000 = 1,143,000. */
    volatile String quoteCurrency = "USD";
    KafkaMessageListenerContainer<String, String> partner;

    @BeforeEach
    void startPartner() throws Exception {
        decide = this::accept;
        quoteCurrency = "USD";
        STUBS.reset();
        ContainerProperties properties = new ContainerProperties(REQUESTS);
        properties.setGroupId("pp-booking-" + UUID.randomUUID());
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "latest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> {
            KafkaEnvelope<JsonNode> request = codec.decode(record.value());
            pp.add(request);
            String type = request.type();
            ReplyPayload<?> reply;
            String replyType;
            if (type.equals(KafkaOperations.PP_08_QUOTE.requestType())) {
                reply = ReplyPayload.ok(quoteReply(request));
                replyType = KafkaOperations.PP_08_QUOTE.replyType();
            } else if (type.equals(KafkaOperations.PP_04_CREATE_BOOKING.requestType())) {
                reply = decide.apply(request);
                replyType = KafkaOperations.PP_04_CREATE_BOOKING.replyType();
            } else if (type.equals(KafkaOperations.PP_06B_LOOKUP_ORDER.requestType())) {
                reply = decide.apply(request);
                replyType = KafkaOperations.PP_06B_LOOKUP_ORDER.replyType();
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

    // ---------------------------------------------------------------- PP-04 accepted, then CP-01

    @Test
    void unreadablePropertyZonePreservesThePageAndCursor() throws Exception {
        Order older = paidOrder();
        pay(older);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(older)), "older stay accepted");
        Order recent = paidOrder(older.customer());
        pay(recent);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(recent)), "recent stay accepted");
        jdbc.update("UPDATE booking_order SET pp_property_time_zone = 'Vietnam' WHERE booking_id = ?::uuid", recent.id());

        String path = "/api/v1/bookings";
        JsonNode together = data(perform(get(path).headers(as(older.customer()))));
        assertThat(together.path("items")).hasSize(2);
        JsonNode first = data(perform(get(path).headers(as(older.customer())).param("limit", "1")));
        assertThat(first.at("/items/0/orderId").asText()).isEqualTo(recent.id());
        assertThat(first.path("nextCursor").asText()).isEqualTo(recent.id());
        JsonNode next = data(perform(get(path).headers(as(older.customer())).param("cursor", recent.id())));
        assertThat(next.at("/items/0/orderId").asText()).isEqualTo(older.id());
    }

    @Test
    void listOwnBookingsChecksActiveReviewsAndPaginatesWithoutLeakingAnotherCustomer() throws Exception {
        String path = "/api/v1/bookings";
        Order order = paidOrder();
        String owner = order.customer();
        assertThat(perform(get(path)).getStatus()).isEqualTo(401);
        assertThat(perform(get(path).header("X-User-Id", owner).header("X-User-Role", "ADMIN")).getStatus())
                .isEqualTo(403);
        assertThat(perform(get(path).headers(as(owner)).param("limit", "51")).getStatus()).isEqualTo(400);
        assertThat(perform(get(path).headers(as(owner)).param("cursor", "invalid")).getStatus()).isEqualTo(400);
        assertThat(data(perform(get(path).headers(as(owner)))).path("items")).isEmpty(); // unpaid
        pay(order);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "PP-04 accepted");
        outcome(order, 2, "APPROVED", "ELIGIBLE");
        waitUntil(() -> "APPROVED".equals(reservationStatus(order)), "CP-01 applied");
        jdbc.update("UPDATE booking_order SET pp_review_eligible_from = now() WHERE booking_id = ?::uuid", order.id());
        String other = UUID.randomUUID().toString();
        assertThat(data(perform(get(path).headers(as(other)).param("customerId", owner))).path("items")).isEmpty();

        JsonNode first = data(perform(get(path).headers(as(owner)))).at("/items/0");
        assertThat(first.path("group").asText()).isEqualTo("NOT_REVIEWED");
        assertThat(first.path("bookingId").asText()).isEqualTo("res-" + order.id());
        assertThat(first.path("bookingStatus").asText()).isEqualTo("CONFIRMED");
        String booking = "res-" + order.id();
        reviewEvent(booking, other, "platform-14", 1, "review.created");
        reviewEvent(booking, owner, "other", 1, "review.created");
        reviewEvent(booking, owner, "platform-14", 2, "review.archived");
        reviewEvent(booking, owner, "platform-14", 1, "review.created");
        assertThat(data(perform(get(path).headers(as(owner)))).at("/items/0/group").asText())
                .isEqualTo("NOT_REVIEWED");

        reviewEvent(booking, owner, "platform-14", 3, "review.created");
        reviewEvent(booking, owner, "platform-14", 3, "review.created");
        reviewEvent(booking, owner, "platform-14", 2, "review.archived");
        assertThat(data(perform(get(path).headers(as(owner)))).at("/items/0/group").asText())
                .isIn("PENDING_AND_ACTIVE", "PAST");
        reviewEvent(booking, owner, "platform-14", 4, "review.archived");
        assertThat(data(perform(get(path).headers(as(owner)))).at("/items/0/group").asText())
                .isEqualTo("NOT_REVIEWED");

        outcome(order, 3, "CANCELLED_BY_PROVIDER", "NOT_ELIGIBLE");
        waitUntil(() -> "CANCELLED_BY_PROVIDER".equals(reservationStatus(order)), "CP-01 cancellation");
        Order rejected = paidOrder(owner);
        jdbc.update("UPDATE booking_order SET status = 'COMPENSATED', paid_at = now() WHERE booking_id = ?::uuid",
                rejected.id());
        JsonNode page = data(perform(get(path).headers(as(owner)).param("limit", "1")));
        assertThat(page.path("items")).hasSize(1);
        assertThat(page.at("/items/0/bookingStatus").asText()).isEqualTo("REJECTED");
        assertThat(page.at("/items/0/bookingId").isNull()).isTrue();
        String cursor = page.path("nextCursor").asText();
        JsonNode next = data(perform(get(path).headers(as(owner)).param("cursor", cursor)));
        assertThat(next.at("/items/0/bookingStatus").asText()).isEqualTo("CANCELLED");
        assertThat(next.at("/items/0/group").asText()).isEqualTo("PAST");
        assertThat(next.path("nextCursor").isNull()).isTrue();
        assertThat(data(perform(get(path).headers(as(other)).param("cursor", cursor))).path("items")).isEmpty();
    }

    @Test
    void theWinnerSendsOnePp04AndCp01DrivesTheStatusEvents() throws Exception {
        Order order = paidOrder();
        pay(order);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "PP-04 accepted");

        List<KafkaEnvelope<JsonNode>> creates = requests(order, "booking.create.request");
        assertThat(creates).hasSize(1);
        JsonNode sent = creates.getFirst().payload();
        assertThat(sent.path("orderId").asText()).isEqualTo(order.id());
        assertThat(sent.path("quoteId").asText()).isEqualTo(order.quoteId());
        assertThat(sent.path("customerId").asText()).isEqualTo(order.customer());
        assertThat(sent.path("customerEmail").asText()).isEqualTo(order.customer() + "@example.com");
        assertThat(sent.path("customerName").isNull()).as("CP has no display name").isTrue();
        assertThat(sent.path("platformId").asText()).isEqualTo("platform-14");
        assertThat(sent.path("providerId").asText()).isEqualTo("p-1");
        assertThat(sent.path("branchId").asText()).isEqualTo("br-1");
        assertThat(sent.path("membership").asText()).isEqualTo("PREMIUM");
        assertThat(sent.path("paymentStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT payment_status FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id())).as("pay-now (M2-41 column)").isEqualTo("SUCCEEDED");
        assertThat(sent.path("cpPaymentId").asText()).isEqualTo(order.paymentId());
        assertThat(sent.path("captureReference").asText()).isEqualTo("CAP-" + order.id());
        assertThat(sent.path("merchantReference").asText()).isEqualTo(order.id());
        assertThat(sent.path("totalAmount").toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
        assertThat(sent.path("baseAmount")).isEqualTo(sent.path("totalAmount"));
        assertThat(sent.path("gatewayAmount")).isEqualTo(sent.path("totalAmount"));
        assertThat(sent.path("fxRate").isNull()).as("a USD quote is not converted").isTrue();
        assertThat(sent.path("fxQuoteId").isNull()).isTrue();
        assertThat(sent.path("paidAt").asText()).isEqualTo("2027-01-05T03:03:58Z");
        assertThat(sent.path("idempotencyKey").asText()).isEqualTo("booking-" + order.id() + "-v1");
        assertThat(quoteStatus(order)).isEqualTo("CONVERTED");
        assertThat(history(order)).containsSubsequence("PAYMENT_PENDING", "PAYMENT_VERIFIED",
                "BOOKING_SUBMISSION_PENDING", "BOOKING_ACCEPTED");

        pay(order); // a redelivered winner event with a new messageId sends nothing new
        Thread.sleep(800);
        assertThat(requests(order, "booking.create.request")).hasSize(1);
        assertThat(events(order, "booking.status.changed")).as("PENDING is not a customer outcome").isEmpty();
        assertThat(events(order, "booking.review.eligibility.changed")).singleElement()
                .satisfies(event -> assertThat(event.path("reviewEligibilityStatus").asText()).isEqualTo("NOT_ELIGIBLE"));

        outcome(order, 2, "APPROVED", "ELIGIBLE");
        waitUntil(() -> "APPROVED".equals(reservationStatus(order)), "CP-01 v2 applied");
        outcome(order, 2, "APPROVED", "ELIGIBLE");   // same version again, new messageId
        outcome(order, 1, "PENDING", "NOT_ELIGIBLE"); // older
        outcome(order, 3, "CANCELLED_BY_CUSTOMER", "NOT_ELIGIBLE");
        waitUntil(() -> "CANCELLED_BY_CUSTOMER".equals(reservationStatus(order)), "CP-01 v3 applied");

        List<JsonNode> status = events(order, "booking.status.changed");
        assertThat(status).extracting(event -> event.path("status").asText()).containsExactly("CONFIRMED", "CANCELLED");
        JsonNode confirmed = status.getFirst();
        assertThat(confirmed.path("bookingId").asText()).isEqualTo("res-" + order.id());
        assertThat(confirmed.path("orderId").asText()).isEqualTo(order.id());
        assertThat(confirmed.path("customerId").asText()).isEqualTo(order.customer());
        assertThat(confirmed.path("providerName").asText()).as("stored from PP-08 (D26)").isEqualTo("Pine House Đà Lạt");
        assertThat(confirmed.path("checkIn").asText()).isEqualTo("2027-01-18");
        assertThat(confirmed.path("total").toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
        assertThat(confirmed.path("reservationVersion").asLong()).isEqualTo(2);
        assertThat(confirmed.has("customerEmail")).as("no contact data on Kafka (§8.16)").isFalse();
        assertThat(events(order, "booking.review.eligibility.changed"))
                .extracting(event -> event.path("reservationVersion").asLong()).containsExactly(1L, 2L, 3L);
        assertThat(jdbc.queryForObject("SELECT last_pp_outcome_version FROM booking_order WHERE booking_id = ?::uuid",
                Long.class, order.id())).isEqualTo(3);
        assertThat(STUBS.refunds).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"SUCCEEDED", "CAPTURED_HELD"})
    void aVndQuoteIsOrderedAndPp04CarriesTheUsdChargeAndItsRate(String status) throws Exception {
        quoteCurrency = "VND";
        Order order = paidOrder();
        assertThat(jdbc.queryForMap("SELECT currency, total_minor, status FROM booking_order WHERE booking_id = ?::uuid",
                order.id())).containsEntry("currency", "VND").containsEntry("total_minor", 1_143_000L)
                .containsEntry("status", "PAYMENT_PENDING");
        JsonNode checkout = STUBS.checkouts.getLast();
        assertThat(checkout.path("amount").toString()).as("Payment converts, Booking sends the quote")
                .isEqualTo("{\"amount\":1143000,\"currency\":\"VND\"}");

        pay(order, money(1_143_000, "VND"), new java.math.BigDecimal("25400"), status);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "PP-04 accepted");

        JsonNode sent = requests(order, "booking.create.request").getFirst().payload();
        assertThat(sent.path("paymentStatus").asText()).isEqualTo(status);
        assertThat(sent.path("totalAmount").toString()).isEqualTo("{\"amount\":1143000,\"currency\":\"VND\"}");
        assertThat(sent.path("baseAmount")).isEqualTo(sent.path("totalAmount"));
        assertThat(sent.path("gatewayAmount").toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
        assertThat(sent.path("fxRate").isNumber()).as("PP v0.6.9 §4.5 sends the rate as a number").isTrue();
        assertThat(sent.path("fxRate").toString()).isEqualTo("25400");
        assertThat(sent.path("fxQuoteId").isNull()).as("the fixed rate has no PayPal fx_id").isTrue();
    }

    @Test
    void aRejectedVndBookingIsRefundedInTheUsdThatWasCaptured() throws Exception {
        quoteCurrency = "VND";
        Order order = paidOrder();
        decide = request -> ReplyPayload.ok(json.createObjectNode().put("orderId", order.id())
                .put("orderDecision", "REJECTED").putNull("bookingId")
                .set("error", json.createObjectNode().put("code", "QUOTE_EXPIRED")
                        .put("message", "The hold expired.").put("retryable", false)));
        pay(order, money(1_143_000, "VND"), new java.math.BigDecimal("25400"));
        waitUntil(() -> "COMPENSATED".equals(status(order)), "refund confirmed");

        assertThat(STUBS.refunds).isNotEmpty().allSatisfy(refund -> assertThat(refund.path("body").path("amount")
                .toString()).isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}"));
    }

    @Test
    void anEscrowWinnerSendsPp04WithItsHeldPaymentStatus() throws Exception {
        // M2-41, contract §8.5 R7: Payment captured into escrow, so PP-04 carries CAPTURED_HELD, not SUCCEEDED.
        Order order = paidOrder();
        pay(order, "CAPTURED_HELD");
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "PP-04 accepted");

        JsonNode sent = requests(order, "booking.create.request").getFirst().payload();
        assertThat(sent.path("paymentStatus").asText()).isEqualTo("CAPTURED_HELD");
        assertThat(sent.path("captureReference").asText()).isEqualTo("CAP-" + order.id());
        assertThat(sent.path("baseAmount")).isEqualTo(sent.path("totalAmount"));
        assertThat(jdbc.queryForObject("SELECT payment_status FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id())).isEqualTo("CAPTURED_HELD");
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = "PAYMENT_PENDING")
    void aWinnerWithoutAPaidStatusIsConsumedButNeverSubmitted(String paymentStatus) throws Exception {
        Order order = paidOrder();
        String messageId = pay(order, paymentStatus);
        waitUntil(() -> jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM inbox_message
                    WHERE consumer = 'booking-service.payment-events' AND message_id = ?)
                """, Boolean.class, messageId), "invalid payment event consumed");
        assertThat(status(order)).isEqualTo("PAYMENT_PENDING");
        assertThat(requests(order, "booking.create.request")).isEmpty();
    }

    @Test
    void anIdentityOutageDelaysPp04UntilTheEmailIsKnown() throws Exception {
        Order order = paidOrder();
        STUBS.identity.add(503);
        STUBS.identity.add(503);
        pay(order);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "PP-04 accepted after Identity recovered");
        assertThat(STUBS.contactReads(order.customer())).isGreaterThanOrEqualTo(3);
        assertThat(requests(order, "booking.create.request")).hasSize(1);
    }

    @Test
    void aBookingDatabaseOutageDelaysTheWinnerEventInsteadOfDroppingIt() throws Exception {
        Order order = paidOrder();
        var listener = listeners.getListenerContainer("booking-payment-events");
        waitUntil(() -> listener.getAssignedPartitions() != null && !listener.getAssignedPartitions().isEmpty(),
                "Booking's payment listener assignment");
        // Spring's default tries ten times (about 5 s here) and skips the record; the order would stay unpaid-for.
        jdbc.execute("ALTER TABLE inbox_message RENAME TO inbox_message_away");
        try {
            pay(order);
            Thread.sleep(7_000);
            assertThat(status(order)).as("nothing can be stored while the table is away").isEqualTo("PAYMENT_PENDING");
        } finally {
            jdbc.execute("ALTER TABLE inbox_message_away RENAME TO inbox_message");
        }
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "the same winner event handled after recovery");
        assertThat(requests(order, "booking.create.request")).hasSize(1);
    }

    @Test
    void cp01BeforeThePp04ReplySettlesTheOrderAndTheLateReplyChangesNothing() throws Exception {
        Order order = paidOrder();
        decide = request -> null; // PP decides but its reply is slow
        pay(order);
        waitUntil(() -> !requests(order, "booking.create.request").isEmpty(), "PP-04 sent");
        outcome(order, 1, "PENDING", "NOT_ELIGIBLE");
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "accepted through CP-01");
        int sends = requests(order, "booking.create.request").size();
        Thread.sleep(1_500);
        assertThat(requests(order, "booking.create.request")).as("an accepted order is not resent").hasSize(sends);
        assertThat(status(order)).isEqualTo("BOOKING_ACCEPTED");
    }

    // ---------------------------------------------------------------- lost reply → PP-06b

    @Test
    void aLostReplyIsReconciledByLookupAndTheSamePp04NeverRefunds() throws Exception {
        Order order = paidOrder();
        int[] lookups = {0};
        decide = request -> {
            if (request.type().equals("booking.create.request")) {
                return null; // every PP-04 reply is lost
            }
            lookups[0]++;
            if (lookups[0] == 1) {
                return ReplyPayload.ok(json.createObjectNode().put("orderId", order.id())
                        .put("orderDecision", "UNKNOWN").putNull("bookingId").putNull("booking").putNull("error"));
            }
            ObjectNode found = json.createObjectNode().put("orderId", order.id()).put("orderDecision", "ACCEPTED")
                    .put("bookingId", "res-" + order.id()).putNull("error");
            found.set("booking", summary(order, 1, "PENDING"));
            return ReplyPayload.ok(found);
        };
        pay(order);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "accepted after reconciliation");

        assertThat(history(order)).containsSubsequence("BOOKING_SUBMISSION_PENDING", "RECONCILIATION_REQUIRED",
                "BOOKING_ACCEPTED");
        // The resent PP-04 travels through the outbox relay, so it can reach PP after the lookup reply settled the order.
        waitUntil(() -> requests(order, "booking.create.request").size() >= 3,
                "2 sends, then the same PP-04 again after UNKNOWN");
        List<KafkaEnvelope<JsonNode>> creates = requests(order, "booking.create.request");
        assertThat(creates.stream().map(c -> c.payload().path("idempotencyKey").asText()).distinct())
                .containsExactly("booking-" + order.id() + "-v1");
        assertThat(creates.stream().map(c -> c.payload().path("customerEmail").asText()).distinct()).hasSize(1);
        assertThat(requests(order, "booking.lookup.request")).allSatisfy(lookup -> assertThat(lookup.payload())
                .isEqualTo(json.readTree("{\"platformId\":\"platform-14\",\"customerId\":\"%s\",\"orderId\":\"%s\"}"
                        .formatted(order.customer(), order.id()))));
        assertThat(STUBS.refunds).as("a lost reply or UNKNOWN never refunds").isEmpty();
    }

    @Test
    void anUnknownPp04ReplyIsReconciledByLookup() throws Exception {
        Order order = paidOrder();
        decide = request -> request.type().equals("booking.create.request")
                ? ReplyPayload.ok(json.createObjectNode().put("orderId", order.id()).put("orderDecision", "UNKNOWN")
                        .putNull("bookingId").putNull("booking").putNull("error"))
                : accept(request);
        pay(order);
        waitUntil(() -> "BOOKING_ACCEPTED".equals(status(order)), "accepted after PP-06b");
        assertThat(history(order)).containsSubsequence("BOOKING_SUBMISSION_PENDING", "RECONCILIATION_REQUIRED",
                "BOOKING_ACCEPTED");
        assertThat(STUBS.refunds).isEmpty();
    }

    @Test
    void anEnvelopeErrorIsNotADecisionAndIsReconciled() throws Exception {
        Order order = paidOrder();
        decide = request -> request.type().equals("booking.create.request")
                ? ReplyPayload.failed(new ReplyError("VALIDATION_ERROR", "cannot identify", false))
                : ReplyPayload.ok(json.createObjectNode().put("orderId", order.id()).put("orderDecision", "UNKNOWN")
                        .putNull("bookingId").putNull("booking").putNull("error"));
        pay(order);
        waitUntil(() -> "RECONCILIATION_REQUIRED".equals(status(order)), "reconciliation");
        waitUntil(() -> !requests(order, "booking.lookup.request").isEmpty(), "PP-06b sent");
        Thread.sleep(800);
        assertThat(status(order)).isEqualTo("RECONCILIATION_REQUIRED");
        assertThat(STUBS.refunds).isEmpty();
    }

    // ---------------------------------------------------------------- rejection → one refund

    @ParameterizedTest
    @ValueSource(strings = {"booking.create.request", "booking.lookup.request"})
    void captureAlreadyUsedRequiresManualReconciliation(String decisionSource) throws Exception {
        Order order = paidOrder();
        decide = request -> request.type().equals(decisionSource)
                ? ReplyPayload.ok(json.createObjectNode().put("orderId", order.id()).put("orderDecision", "REJECTED")
                        .putNull("bookingId").set("error", json.createObjectNode().put("code", "CAPTURE_ALREADY_USED")))
                : null;
        pay(order);
        waitUntil(() -> "BOOKING_REJECTED".equals(status(order)), "capture ownership review");
        assertThat(requests(order, decisionSource)).isNotEmpty();
        assertThat(history(order)).doesNotContain("COMPENSATION_PENDING");
        assertThat(jdbc.queryForMap("""
                SELECT rejection_code, compensation_operation_id, compensation_next_at, reconcile_next_at
                FROM booking_order WHERE booking_id = ?::uuid
                """, order.id())).containsEntry("rejection_code", "CAPTURE_ALREADY_USED")
                .containsEntry("compensation_operation_id", null).containsEntry("compensation_next_at", null)
                .containsEntry("reconcile_next_at", null);
        assertThat(STUBS.refunds).isEmpty();
    }

    @Test
    void aCaptureConflictQueuedByAnOlderWorkerIsNotClaimed() throws Exception {
        Order order = paidOrder();
        jdbc.update("""
                UPDATE booking_order SET status = 'COMPENSATION_PENDING', rejection_code = 'CAPTURE_ALREADY_USED',
                    compensation_operation_id = ?, compensation_next_at = now() - interval '1 minute'
                WHERE booking_id = ?::uuid
                """, "refund-" + order.id() + "-v1", order.id());
        compensation.compensateDue();
        assertThat(jdbc.queryForObject("SELECT compensation_attempts FROM booking_order WHERE booking_id = ?::uuid",
                Integer.class, order.id())).isZero();
        assertThat(STUBS.refunds).isEmpty();
    }

    @Test
    void aDefinitiveRejectionIsRefundedOnceWithOneOperation() throws Exception {
        Order order = paidOrder();
        decide = request -> ReplyPayload.ok(json.createObjectNode().put("orderId", order.id())
                .put("orderDecision", "REJECTED").putNull("bookingId")
                .set("error", json.createObjectNode().put("code", "QUOTE_EXPIRED")
                        .put("message", "The hold expired.").put("retryable", false)));
        STUBS.refundAnswers.add("{\"status\":\"PENDING\"}");
        pay(order);
        waitUntil(() -> "COMPENSATED".equals(status(order)), "refund confirmed");

        assertThat(history(order)).containsSubsequence("BOOKING_SUBMISSION_PENDING", "BOOKING_REJECTED",
                "COMPENSATION_PENDING", "COMPENSATED");
        assertThat(STUBS.refunds).hasSizeGreaterThanOrEqualTo(2).allSatisfy(refund -> {
            assertThat(refund.path("path").asText()).isEqualTo(
                    "/internal/v1/booking-payments/" + order.paymentId() + "/refunds");
            assertThat(refund.path("body").path("operationId").asText()).isEqualTo("refund-" + order.id() + "-v1");
            assertThat(refund.path("body").path("orderId").asText()).isEqualTo(order.id());
            assertThat(refund.path("body").path("amount").toString())
                    .isEqualTo("{\"amount\":4500,\"currency\":\"USD\"}");
            assertThat(refund.path("body").path("reasonCode").asText()).isEqualTo("BOOKING_REJECTED");
        });
        assertThat(jdbc.queryForMap("SELECT rejection_code, compensation_reference FROM booking_order "
                + "WHERE booking_id = ?::uuid", order.id())).containsEntry("rejection_code", "QUOTE_EXPIRED")
                .containsEntry("compensation_reference", "REF-1");
        int calls = STUBS.refunds.size();
        Thread.sleep(600);
        assertThat(STUBS.refunds).as("a final refund is not asked again").hasSize(calls);
        assertThat(events(order, "booking.status.changed")).isEmpty();
    }

    @Test
    void aRejectionCodeThatIsNotADecisionDoesNotRefund() throws Exception {
        Order order = paidOrder();
        decide = request -> request.type().equals("booking.create.request")
                ? ReplyPayload.ok(json.createObjectNode().put("orderId", order.id()).put("orderDecision", "REJECTED")
                        .putNull("bookingId").set("error", json.createObjectNode().put("code", "ROOM_NOT_AVAILABLE")))
                : null;
        pay(order);
        waitUntil(() -> "RECONCILIATION_REQUIRED".equals(status(order)), "reconciliation");
        Thread.sleep(500);
        assertThat(STUBS.refunds).isEmpty();
    }

    // ---------------------------------------------------------------- PP stand-in

    private ReplyPayload<?> accept(KafkaEnvelope<JsonNode> request) {
        String orderId = request.payload().path("orderId").asText();
        if (request.type().equals("booking.lookup.request")) {
            ObjectNode found = json.createObjectNode().put("orderId", orderId).put("orderDecision", "ACCEPTED")
                    .put("bookingId", "res-" + orderId).putNull("error");
            found.set("booking", summary(new Order(orderId, null, null, null), 1, "PENDING"));
            return ReplyPayload.ok(found);
        }
        ObjectNode decision = json.createObjectNode().put("orderId", orderId).put("orderDecision", "ACCEPTED")
                .put("bookingId", "res-" + orderId).put("platformId", "platform-14").put("providerId", "p-1")
                .put("branchId", "br-1").put("bookingStatus", "PENDING").put("reservationVersion", 1)
                .put("checkIn", "2027-01-18").put("checkOut", "2027-01-20").putNull("reviewEligibleFrom")
                .put("reviewEligibilityStatus", "NOT_ELIGIBLE").put("propertyTimeZone", "Asia/Ho_Chi_Minh");
        decision.putNull("error");
        return ReplyPayload.ok(decision);
    }

    private ObjectNode summary(Order order, long version, String status) {
        return json.createObjectNode().put("bookingId", "res-" + order.id()).put("orderId", order.id())
                .put("platformId", "platform-14").put("providerId", "p-1").put("providerName", "Pine House Đà Lạt")
                .put("branchId", "br-1").put("reservationVersion", version).put("bookingStatus", status)
                .put("reviewEligibilityStatus", "NOT_ELIGIBLE").put("propertyTimeZone", "Asia/Ho_Chi_Minh");
    }

    private JsonNode quoteReply(KafkaEnvelope<JsonNode> request) {
        ObjectNode reply = ((ObjectNode) request.payload().deepCopy());
        reply.remove("customerId");
        reply.put("quoteId", "q-" + request.payload().path("quoteRequestId").asText());
        reply.put("providerId", "p-1").put("branchId", "br-1").put("membership", "PREMIUM").put("discountPackageId", "d-1");
        boolean vnd = "VND".equals(quoteCurrency);
        reply.set("subtotalAmount", vnd ? money(1_270_000, "VND") : money(5000));
        reply.set("discountAmount", vnd ? money(127_000, "VND") : money(500));
        reply.set("totalAmount", vnd ? money(1_143_000, "VND") : money(4500));
        reply.put("expiresAt", Instant.now().plus(Duration.ofMinutes(10)).toString());
        reply.put("inventoryHoldStatus", "HELD");
        reply.put("providerName", "Pine House Đà Lạt").put("roomName", "Garden Double");
        return reply;
    }

    private JsonNode money(long amount) {
        return money(amount, "USD");
    }

    private JsonNode money(long amount, String currency) {
        return json.createObjectNode().put("amount", amount).put("currency", currency);
    }

    // ---------------------------------------------------------------- helpers

    record Order(String id, String customer, String quoteId, String paymentId) {
    }

    /** HTTP-18 then HTTP-19, as the SPA does; the order waits for Payment's winner event. */
    private Order paidOrder() throws Exception {
        return paidOrder(UUID.randomUUID().toString());
    }

    private Order paidOrder(String customer) throws Exception {
        JsonNode quote = data(perform(post("/api/v1/booking-quotes").headers(as(customer))
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"roomId":"room-%s","checkIn":"2027-01-18","checkOut":"2027-01-20","quantity":1,"adults":2}
                        """.formatted(UUID.randomUUID()))));
        JsonNode checkout = data(perform(post("/api/v1/bookings").headers(as(customer))
                .header("Idempotency-Key", "key-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"quoteId\":\"%s\",\"quoteRequestId\":\"%s\",\"paymentProvider\":\"PAYPAL\"}".formatted(
                        quote.path("quoteId").asText(), quote.path("quoteRequestId").asText()))));
        assertThat(jdbc.queryForObject("SELECT provider_name FROM booking_order WHERE booking_id = ?::uuid",
                String.class, checkout.path("orderId").asText())).isEqualTo("Pine House Đà Lạt");
        return new Order(checkout.path("orderId").asText(), customer, quote.path("quoteId").asText(),
                checkout.path("cpPaymentId").asText());
    }

    /** Payment's {@code payment.attempt.succeeded} for the order's attempt (pay-now). */
    private void pay(Order order) throws Exception {
        pay(order, "SUCCEEDED");
    }

    /** The same with Payment's status: {@code SUCCEEDED} (pay-now) or {@code CAPTURED_HELD} (escrow, M2-41). */
    private String pay(Order order, String paymentStatus) throws Exception {
        return pay(order, money(4500), null, paymentStatus);
    }

    private void pay(Order order, JsonNode amount, java.math.BigDecimal fxRate) throws Exception {
        pay(order, amount, fxRate, "SUCCEEDED");
    }

    private String pay(Order order, JsonNode amount, java.math.BigDecimal fxRate, String paymentStatus) throws Exception {
        ObjectNode payload = json.createObjectNode().put("paymentId", order.paymentId()).put("purpose", "BOOKING")
                .put("purposeRefId", order.id()).put("customerId", order.customer()).put("paymentProvider", "PAYPAL")
                .put("paymentStatus", paymentStatus).put("captureReference", "CAP-" + order.id())
                .put("merchantReference", order.id()).put("paidAt", "2027-01-05T03:03:58Z");
        payload.set("amount", amount);
        payload.set("gatewayAmount", money(4500));
        payload.put("fxRate", fxRate).putNull("fxQuoteId");
        if (paymentStatus == null) payload.remove("paymentStatus");
        var event = KafkaEnvelope.event("payment.attempt.succeeded", order.id(), payload);
        kafka.send(PAYMENT_EVENTS, order.id(), codec.encode(event)).get(10, TimeUnit.SECONDS);
        return event.messageId();
    }

    /** CP-01 {@code booking.outcome.changed}. */
    private void reviewEvent(String booking, String owner, String platform, int version, String type) throws Exception {
        String reviewId = version < 3 ? "rev-1-original" : "rev-1-recreated";
        var change = Map.of("bookingId", booking, "customerId", owner, "platformId", platform, "version", version,
                "reviewId", reviewId, "occurredAt", java.time.Instant.now().toString());
        var event = KafkaEnvelope.event(type, reviewId, change);
        kafka.send("rs.cp.rating.events", booking, codec.encode(event)).get(10, TimeUnit.SECONDS);
        // Wait for the inbox commit even when a stale version must leave the projection unchanged.
        waitUntil(() -> jdbc.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM inbox_message
                    WHERE consumer = 'booking-service.review-events' AND message_id = ?)
                """, Boolean.class, event.messageId()), "review event consumed");
    }

    private void outcome(Order order, long version, String status, String eligibility) throws Exception {
        ObjectNode payload = json.createObjectNode().put("bookingId", "res-" + order.id()).put("orderId", order.id())
                .put("customerId", order.customer()).put("platformId", "platform-14").put("providerId", "p-1")
                .put("branchId", "br-1").put("reservationVersion", version).put("status", status)
                .put("reviewEligibilityStatus", eligibility).put("propertyTimeZone", "Asia/Ho_Chi_Minh")
                .put("updatedAt", Instant.now().toString());
        if ("ELIGIBLE".equals(eligibility)) {
            payload.put("reviewEligibleFrom", "2027-01-17T17:00:00Z");
        }
        kafka.send(OUTCOMES, "res-" + order.id(), codec.encode(KafkaEnvelope.event("booking.outcome.changed",
                "res-" + order.id(), payload))).get(10, TimeUnit.SECONDS);
    }

    private List<KafkaEnvelope<JsonNode>> requests(Order order, String type) {
        return pp.stream().filter(r -> r.type().equals(type))
                .filter(r -> order.id().equals(r.payload().path("orderId").asText())).toList();
    }

    private List<JsonNode> events(Order order, String type) {
        return jdbc.queryForList("""
                SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.booking.events'
                    AND envelope->>'type' = ? AND envelope->'payload'->>'orderId' = ? ORDER BY id
                """, String.class, type, order.id()).stream().map(this::tree).map(e -> e.path("payload")).toList();
    }

    private String status(Order order) {
        return jdbc.queryForObject("SELECT status FROM booking_order WHERE booking_id = ?::uuid", String.class,
                order.id());
    }

    private String reservationStatus(Order order) {
        return jdbc.queryForObject("SELECT pp_reservation_status FROM booking_order WHERE booking_id = ?::uuid",
                String.class, order.id());
    }

    private String quoteStatus(Order order) {
        return jdbc.queryForObject("SELECT status FROM booking_quote WHERE pp_quote_id = ?", String.class,
                order.quoteId());
    }

    private List<String> history(Order order) {
        return jdbc.queryForList("SELECT to_status FROM booking_status_history WHERE booking_id = ?::uuid "
                + "ORDER BY history_id", String.class, order.id());
    }

    private static org.springframework.http.HttpHeaders as(String customer) {
        org.springframework.http.HttpHeaders headers = new org.springframework.http.HttpHeaders();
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

    /** Payment ({@code /internal/v1/booking-payments}, refunds) and Identity ({@code /internal/v1/customers}). */
    static final class Stubs {
        final HttpServer server;
        final ObjectMapper mapper = new ObjectMapper();
        final List<JsonNode> refunds = new CopyOnWriteArrayList<>();
        final Queue<String> refundAnswers = new ConcurrentLinkedQueue<>();
        final Queue<Integer> identity = new ConcurrentLinkedQueue<>();
        final List<String> contacts = new CopyOnWriteArrayList<>();
        final List<JsonNode> checkouts = new CopyOnWriteArrayList<>();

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

        void reset() {
            refunds.clear();
            refundAnswers.clear();
            identity.clear();
            contacts.clear();
            checkouts.clear();
        }

        long contactReads(String customer) {
            return contacts.stream().filter(customer::equals).count();
        }

        private void payment(HttpExchange exchange) throws IOException {
            String path = exchange.getRequestURI().getPath();
            JsonNode request = mapper.readTree(exchange.getRequestBody());
            String answer;
            if (path.endsWith("/refunds")) {
                refunds.add(mapper.createObjectNode().put("path", path).set("body", request));
                String queued = refundAnswers.poll();
                answer = queued != null ? queued : "{\"status\":\"SUCCEEDED\",\"refundReference\":\"REF-1\"}";
                send(exchange, 200, answer);
                return;
            }
            checkouts.add(request);
            answer = """
                    {"cpPaymentId":"%s","paymentProvider":"PAYPAL","paymentStatus":"PAYER_ACTION_REQUIRED",
                     "checkoutUrl":"https://www.sandbox.paypal.com/checkoutnow?token=ORDER-1","expiresAt":"%s"}"""
                    .formatted(UUID.nameUUIDFromBytes(request.path("attemptKey").asText()
                            .getBytes(StandardCharsets.UTF_8)), request.path("payBy").asText());
            send(exchange, 201, answer);
        }

        private void contact(HttpExchange exchange) throws IOException {
            String customer = exchange.getRequestURI().getPath().split("/")[4];
            contacts.add(customer);
            Integer status = identity.poll();
            if (status != null && status != 200) {
                send(exchange, status, "{\"error\":{\"code\":\"SERVICE_UNAVAILABLE\"}}");
                return;
            }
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
