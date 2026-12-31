package vn.rmit.roomscanner.cp.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.payment.messaging.PaymentOperationListener;
import vn.rmit.roomscanner.cp.payment.service.ProviderAccountImporter;
import vn.rmit.roomscanner.cp.payment.service.ReconciliationSweep;

/**
 * M2-40 Payment half: PP-09 intake and acknowledgement, the R4 binding check, REFUND and RETURN_PAYOUT against the
 * PayPal stub, one CP-05 per operation, the sweep and the provider account loader. The listener is called
 * directly with the wire JSON (the module has no Kafka container); replies and results are read from the outbox.
 */
@Testcontainers
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cp.payment.fx.vietcombank.enabled=false",
        "cp.payment.fx.paypal-quotes=false",
        "cp.payment.fx.fixed-rates.VND=25400",
        "cp.messaging.outbox.relay-enabled=false",
        "cp.payment.operation-listener.enabled=false",
        "cp.payment.escrow.enabled=true",
        "cp.payment.providers.paypal.capabilities=PAY_NOW,REFUND,RETURN_PAYOUT,AUTHORIZE,CAPTURE",
        "cp.payment.frontend-base-url=https://app.example",
        "cp.payment.callback-base-url=https://app.example",
        "cp.payment.expiry-sweep=1h",
        "cp.payment.reconciliation.interval=1h",
        "cp.payment.reconciliation.backoff=200ms",
        "cp.payment.reconciliation.max-backoff=400ms",
        "cp.payment.paypal.client-id=" + PayPalStub.CLIENT_ID,
        "cp.payment.paypal.client-secret=" + PayPalStub.CLIENT_SECRET,
        "cp.payment.paypal.webhook-id=" + PayPalStub.WEBHOOK_ID,
        "cp.payment.paypal.read-timeout=1s",
        "cp.payment.paypal.connect-timeout=1s"})
class PaymentOperationTests {

    private static final String ACK_TOPIC = "rs.pp.payment.command.response";
    private static final String RESULT_TOPIC = "rs.pp.payment.command.result";
    private static final String PLATFORM = "platform-14";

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
                    "NOTIFICATION_DB_PASSWORD", "notification-test-password"));

    static final PayPalStub PAYPAL;
    static final BindingStub BOOKING = new BindingStub();
    static final Path SECRETS;

    static {
        try {
            PAYPAL = new PayPalStub();
            SECRETS = Files.createTempDirectory("cp-provider-secrets");
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("PAYMENT_DB_HOST", SHARED_CLUSTER::getHost);
        registry.add("PAYMENT_DB_PORT", () -> SHARED_CLUSTER.getMappedPort(5432));
        registry.add("PAYMENT_DB_PASSWORD", () -> "payment-test-password");
        registry.add("cp.payment.paypal.base-url", PAYPAL::url);
        registry.add("cp.payment.booking.base-url", BOOKING::url);
        registry.add("cp.payment.booking.load-balanced", () -> "false");
        registry.add("cp.payment.provider-accounts.secrets-dir", SECRETS::toString);
    }

    @AfterAll
    static void stopStubs() {
        PAYPAL.stop();
        BOOKING.server.stop(0);
    }

    /** Plays Booking's {@code GET /internal/v1/booking-orders/{orderId}/binding?bookingId=}. */
    static final class BindingStub {
        final HttpServer server;
        final Map<String, String> bindings = new ConcurrentHashMap<>();
        final List<String> calls = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile int status = 200;

        BindingStub() {
            try {
                server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            } catch (IOException failure) {
                throw new IllegalStateException(failure);
            }
            server.createContext("/internal/v1/booking-orders/", exchange -> {
                String path = exchange.getRequestURI().getPath();
                String orderId = path.substring("/internal/v1/booking-orders/".length()).replace("/binding", "");
                String bookingId = String.valueOf(exchange.getRequestURI().getQuery()).replace("bookingId=", "");
                calls.add(orderId);
                String body = bindings.get(orderId + "|" + bookingId);
                int code = status != 200 ? status : body == null ? 404 : 200;
                String reply = code == 200 ? body : code == 404 ? "{\"error\":{\"code\":\"BINDING_NOT_FOUND\"}}"
                        : "{\"error\":{\"code\":\"UNAVAILABLE\"}}";
                byte[] bytes = reply.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort();
        }

        void bind(UUID orderId, String bookingId, String paymentId, String providerId, long total) {
            bind(orderId, bookingId, paymentId, providerId, total, "USD", "CANCELLED_BY_PROVIDER");
        }

        void bind(UUID orderId, String bookingId, String paymentId, String providerId, long total,
                  String currency, String status) {
            bindings.put(orderId + "|" + bookingId, """
                    {"orderId":"%s","bookingId":"%s","customerId":"%s","platformId":"%s","providerId":"%s",\
                    "cpPaymentId":"%s","paymentProvider":"PAYPAL","totalAmount":{"amount":%d,"currency":"%s"},\
                    "reservationStatus":"%s","orderStatus":"BOOKING_ACCEPTED"}"""
                    .formatted(orderId, bookingId, UUID.randomUUID(), PLATFORM, providerId, paymentId, total, currency, status));
        }
    }

    @Autowired
    private MockMvc mvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper json;
    @Autowired
    private PaymentOperationListener listener;
    @Autowired
    private vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter payPalAdapter;
    @Autowired
    private ReconciliationSweep sweep;
    @Autowired
    private ProviderAccountImporter importer;
    @Autowired
    private org.springframework.kafka.listener.DefaultErrorHandler kafkaErrors;
    @Autowired
    private org.springframework.core.env.Environment environment;

    private final EnvelopeCodec codec = new EnvelopeCodec();

    private UUID customer;
    private UUID order;
    private String booking;
    private String provider;

    @BeforeEach
    void fresh() {
        PAYPAL.reset();
        BOOKING.status = 200;
        BOOKING.calls.clear();
        customer = UUID.randomUUID();
        order = UUID.randomUUID();
        booking = "b-" + UUID.randomUUID();
        provider = "p-" + UUID.randomUUID().toString().substring(0, 8);
    }

    // ------------------------------------------------------------------ wiring

    @Test
    void theConsumerUsesAMachine4GroupAndRetriesDatabaseErrors() {
        assertThat(environment.getProperty("spring.kafka.consumer.group-id")).isEqualTo("rs.cp.payment");
        try {
            assertThat(kafkaErrors.removeClassification(org.springframework.dao.DataAccessException.class))
                    .as("database errors are retried, not skipped").isTrue();
            assertThat(kafkaErrors.removeClassification(org.springframework.dao.DataIntegrityViolationException.class))
                    .as("a value the database refuses is skipped").isFalse();
        } finally {
            kafkaErrors.addRetryableExceptions(org.springframework.dao.DataAccessException.class);
            kafkaErrors.addNotRetryableExceptions(org.springframework.dao.DataIntegrityViolationException.class);
        }
    }

    // ------------------------------------------------------------------ REFUND

    @Test
    void aRefundRunsOnceWithItsRequestIdAndReportsOneResult() throws Exception {
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String operation = "op-refund-" + UUID.randomUUID();
        KafkaEnvelope<Map<String, Object>> request = command(operation, "REFUND", paymentId, 4500);

        listener.onMessage(codec.encode(request));

        JsonNode ack = acks(operation).get(0);
        assertThat(ack.path("type").asText()).isEqualTo("payment.operation.acknowledged");
        assertThat(ack.path("correlationId").asText()).isEqualTo(request.correlationId());
        assertThat(ack.path("attempt").asInt()).isEqualTo(1);
        assertThat(ack.at("/payload/data/status").asText()).as("PENDING until PayPal answered").isEqualTo("PENDING");
        assertThat(ack.at("/payload/data/idempotencyKey").asText()).isEqualTo("key-" + operation);

        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId))
                .containsExactly("cp-" + operation);
        assertThat(paymentStatus(paymentId)).as("a full refund moves the payment").isEqualTo("REFUNDED");
        JsonNode result = singleResult(operation);
        assertThat(result.path("type").asText()).isEqualTo("payment.operation.result");
        assertThat(result.path("correlationId").asText()).isEqualTo(request.correlationId());
        assertThat(result.has("attempt")).isFalse();
        JsonNode data = result.path("payload");
        assertThat(data.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(data.path("providerOperationReference").asText()).isEqualTo("REF-CAP-" + orderRef(paymentId));
        assertThat(data.path("operation").asText()).isEqualTo("REFUND");
        assertThat(data.path("orderId").asText()).isEqualTo(order.toString());
        assertThat(data.path("bookingId").asText()).isEqualTo(booking);
        assertThat(data.path("cpPaymentId").asText()).isEqualTo(paymentId);
        assertThat(data.path("providerId").asText()).isEqualTo(provider);
        assertThat(data.path("amount").asLong()).isEqualTo(4500);
        assertThat(data.path("currency").asText()).isEqualTo("USD");
        assertThat(data.path("failureCode").isNull()).isTrue();
        assertThat(data.path("completedAt").asText()).isNotBlank();

        // Broker redelivery (same messageId): dropped by the inbox, no second reply or PSP call.
        listener.onMessage(codec.encode(request));
        assertThat(acks(operation)).hasSize(1);
        // PP resend (new messageId, same operation): the stored final state is replayed.
        KafkaEnvelope<Map<String, Object>> resend = request.resend();
        listener.onMessage(codec.encode(resend));
        List<JsonNode> acks = acks(operation);
        assertThat(acks).hasSize(2);
        assertThat(acks.get(1).at("/payload/data/status").asText()).isEqualTo("SUCCEEDED");
        assertThat(acks.get(1).at("/payload/data/providerOperationReference").asText())
                .isEqualTo("REF-CAP-" + orderRef(paymentId));
        assertThat(acks.get(1).path("attempt").asInt()).isEqualTo(2);
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isEqualTo(1);
        singleResult(operation);
    }

    @Test
    void anEscrowCaptureIsReturnedByARefundOnly() throws Exception {
        // M2-41: held funds are in the platform account, so PP-09 REFUND of the capture returns them (ESCROW.md
        // rule 4); a RETURN_PAYOUT from the provider's account would pay the customer twice.
        String paymentId = winner(4500);
        jdbc.update("UPDATE payment_transaction SET status = 'CAPTURED_HELD', capture_mode = 'ESCROW' "
                + "WHERE payment_id = ?::uuid", paymentId);
        BOOKING.bind(order, booking, paymentId, provider, 4500);

        String payout = "op-escrow-payout-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(payout, "RETURN_PAYOUT", paymentId, 4500)));
        assertThat(resultData(payout).path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(resultData(payout).path("failureCode").asText()).isEqualTo("ESCROW_REFUND_ONLY");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();

        String refund = "op-escrow-refund-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", paymentId, 4500)));
        assertThat(resultData(refund).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
    }

    @Test
    void aPartialRefundKeepsThePaymentAndASecondReturnOrAnExcessIsRefused() throws Exception {
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);

        String excess = "op-excess-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(excess, "REFUND", paymentId, 4501)));
        assertThat(resultData(excess).path("failureCode").asText()).isEqualTo("AMOUNT_EXCEEDS_CAPTURE");

        String partial = "op-partial-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(partial, "REFUND", paymentId, 1000)));
        assertThat(resultData(partial).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).findFirst().orElseThrow().body())
                .contains("\"value\":\"10.00\"");
        assertThat(paymentStatus(paymentId)).as("a partial refund is tracked on the operation only")
                .isEqualTo("SUCCEEDED");

        String second = "op-second-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(second, "REFUND", paymentId, 1000)));
        assertThat(resultData(second).path("status").asText()).isEqualTo("FAILED");
        assertThat(resultData(second).path("failureCode").asText()).isEqualTo("ALREADY_RETURNED");
        assertThat(resultData(second).path("providerOperationReference").isNull()).isTrue();
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isEqualTo(1);
    }

    @Test
    void theSameOperationOrKeyWithAnotherPayloadIsAConflictAndChangesNothing() throws Exception {
        String paymentId = winner(4500);
        String operation = "op-conflict-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(operation, "REFUND", paymentId, 4500))); // no binding: PENDING

        listener.onMessage(codec.encode(command(operation, "REFUND", paymentId, 4000)));
        JsonNode conflict = acks(operation).get(1);
        assertThat(conflict.at("/payload/error/code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT");
        assertThat(conflict.at("/payload/error/retryable").asBoolean()).isFalse();
        assertThat(conflict.at("/payload/data").isMissingNode()).isTrue();

        String other = "op-other-" + UUID.randomUUID();
        KafkaEnvelope<Map<String, Object>> sameKey = command(other, "REFUND", paymentId, 4500);
        sameKey.payload().put("idempotencyKey", "key-" + operation);
        listener.onMessage(codec.encode(sameKey));
        assertThat(acks(other)).singleElement()
                .satisfies(ack -> assertThat(ack.at("/payload/error/code").asText()).isEqualTo("IDEMPOTENCY_CONFLICT"));

        assertThat(jdbc.queryForObject("SELECT amount_minor FROM payment_operation WHERE operation_id = ?", Long.class,
                operation)).isEqualTo(4500);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_operation WHERE operation_id = ?", Integer.class,
                other)).isZero();
        assertThat(results(operation)).isEmpty();
    }

    @Test
    void aCommandThatDoesNotMatchTheBindingFailsWithoutAPspCall() throws Exception {
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, "p-someone-else", 4500);
        String operation = "op-mismatch-" + UUID.randomUUID();

        listener.onMessage(codec.encode(command(operation, "REFUND", paymentId, 4500)));

        assertThat(resultData(operation).path("status").asText()).isEqualTo("FAILED");
        assertThat(resultData(operation).path("failureCode").asText()).isEqualTo("BINDING_MISMATCH");
        assertThat(resultData(operation).path("providerOperationReference").isNull()).isTrue();
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isZero();
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");

        // Right binding, but the command names another capture than the winner's.
        UUID order2 = UUID.randomUUID();
        order = order2;
        String payment2 = winner(4500);
        BOOKING.bind(order2, booking, payment2, provider, 4500);
        String wrongCapture = "op-capture-" + UUID.randomUUID();
        KafkaEnvelope<Map<String, Object>> request = command(wrongCapture, "REFUND", payment2, 4500);
        request.payload().put("originalCaptureReference", "CAP-NOT-THIS-ONE");
        listener.onMessage(codec.encode(request));
        assertThat(resultData(wrongCapture).path("failureCode").asText()).isEqualTo("BINDING_MISMATCH");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isZero();
    }

    @Test
    void aMissingBindingStaysPendingUntilBookingHasItAndThenRunsOnce() throws Exception {
        String paymentId = winner(4500);
        String operation = "op-wait-" + UUID.randomUUID();

        listener.onMessage(codec.encode(command(operation, "REFUND", paymentId, 4500)));
        assertThat(acks(operation).get(0).at("/payload/data/status").asText()).isEqualTo("PENDING");
        assertThat(operationStatus(operation)).isEqualTo("PENDING");
        BOOKING.status = 503;
        Thread.sleep(250);
        sweep.reconcileOperations();
        assertThat(operationStatus(operation)).as("Booking unavailable: still pending").isEqualTo("PENDING");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).as("never the PSP without a binding").isZero();
        assertThat(results(operation)).isEmpty();

        BOOKING.status = 200;
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        sweepUntilFinal(operation);
        assertThat(resultData(operation).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(BOOKING.calls).hasSizeGreaterThanOrEqualTo(3);
        sweep.reconcileOperations();
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isEqualTo(1);
        singleResult(operation);
    }

    @Test
    void neverReleaseToAnUnregisteredProvider() throws Exception {
        String payment = held();
        jdbc.update("UPDATE provider_account SET status='DISABLED' WHERE pp_provider_id=?", provider);
        assertThat(resultData(release(payment)).path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void expiredRefundWindowBlocksNewSubmissions() throws Exception {
        String payment = held();
        jdbc.update("UPDATE payment_transaction SET captured_at=now()-interval '181 days' WHERE payment_id=?::uuid", payment);
        String refund = "refund-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", payment, 4500)));
        assertThat(resultData(refund).path("failureCode").asText()).isEqualTo("REFUND_WINDOW_EXPIRED");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isZero();
    }

    @Test
    void refundCancelsUnclaimedItemAndWaitsForReturn() throws Exception {
        String payment = held();
        PAYPAL.payout = "UNCLAIMED";
        String id = release(payment);
        String refund = "refund-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", payment, 4500)));
        sweepUntilFinal(id);
        assertThat(resultData(id).path("status").asText()).isEqualTo("FAILED");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts-item/")).isOne();
        sweepUntilFinal(refund);
        assertThat(paymentStatus(payment)).isEqualTo("REFUNDED");
    }

    private String held() throws Exception {
        String payment = winner(4500);
        jdbc.update("UPDATE payment_transaction SET status='CAPTURED_HELD', capture_mode='ESCROW', captured_at=now() "
                + "WHERE payment_id=?::uuid", payment);
        BOOKING.bind(order, booking, payment, provider, 4500, "USD", "APPROVED");
        registerPayee();
        return payment;
    }

    private void registerPayee() {
        jdbc.update("""
                INSERT INTO provider_account (platform_code, pp_provider_id, gateway, purpose, status,
                        receiver, receiver_type, masked_reference)
                VALUES (?, ?, 'PAYPAL', 'RELEASE_PAYEE', 'ACTIVE', 'desk@hotel.example', 'EMAIL', 'mple')
                """, PLATFORM, provider);
    }

    private String release(String payment) throws Exception {
        return release(payment, 4500, "USD");
    }

    private String release(String payment, long amount, String currency) throws Exception {
        String id = "release-" + UUID.randomUUID();
        var message = command(id, "RELEASE", payment, amount);
        message.payload().put("amount", Map.of("amount", amount, "currency", currency));
        message.payload().put("reasonCode", "PROVIDER_APPROVED");
        message.payload().remove("sourceAccountOwner");
        listener.onMessage(codec.encode(message));
        return id;
    }

    @ParameterizedTest
    @ValueSource(ints = {63, 64, 120})
    void releaseKeepsBoundedItemAndFrozenPayloadOnRetry(int length) throws Exception {
        String payment = held();
        String id = "r".repeat(length);
        var payload = command(id, "RELEASE", payment, 4500).payload();
        payload.put("idempotencyKey", "release-" + payment);
        var message = KafkaEnvelope.request("payment.operation.request", payload);
        message.payload().put("reasonCode", "PROVIDER_APPROVED");
        message.payload().remove("sourceAccountOwner");
        PAYPAL.payout = "TIMEOUT";
        listener.onMessage(codec.encode(message));
        PAYPAL.payout = "SUCCESS";
        sweepUntilFinal(id);
        var posts = PAYPAL.calls.stream().filter(c -> c.path().equals("/v1/payments/payouts")).toList();
        assertThat(posts).hasSizeGreaterThanOrEqualTo(2);
        assertThat(posts).extracting(PayPalStub.Call::body).containsOnly(posts.getFirst().body());
        var body = json.readTree(posts.getFirst().body());
        String item = body.at("/items/0/sender_item_id").asText();
        assertThat(item.length()).isBetween(1, 63);
        if (length == 63) assertThat(item).isEqualTo(id);
        assertThat(body.at("/sender_batch_header/sender_batch_id").asText()).isEqualTo("rs-release-" + id);
        assertThat(resultData(id).path("operationId").asText()).isEqualTo(id);
    }

    private String heldVndBooking() throws Exception {
        registerPayee();
        String body = json.writeValueAsString(Map.of("orderId", order, "customerId", customer,
                "attemptKey", "booking-" + order + "-attempt-1", "purpose", "BOOKING", "paymentProvider", "PAYPAL",
                "amount", Map.of("amount", 1143000, "currency", "VND"), "platformCode", PLATFORM,
                "providerId", provider, "checkIn", java.time.LocalDate.now().plusDays(10).toString(),
                "payBy", java.time.Instant.now().plusSeconds(600).toString()));
        String created = mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String payment = json.readTree(created).path("cpPaymentId").asText();
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(payment)))
                .andExpect(status().isSeeOther());
        assertThat(paymentStatus(payment)).isEqualTo("CAPTURED_HELD");
        assertThat(jdbc.queryForMap("SELECT amount_minor, currency, gateway_amount_minor, gateway_currency "
                + "FROM payment_transaction WHERE payment_id=?::uuid", payment))
                .containsEntry("amount_minor", 1143000L).containsEntry("currency", "VND")
                .containsEntry("gateway_amount_minor", 4500L).containsEntry("gateway_currency", "USD");
        BOOKING.bind(order, booking, payment, provider, 1143000, "VND", "APPROVED");
        return payment;
    }

    @Test
    void releasesTheFullUsdCaptureForAVndBookingAndKeepsEscrowStatus() throws Exception {
        String payment = heldVndBooking();
        var capture = PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture")).findFirst().orElseThrow();
        var charged = json.readTree(capture.body()).path("amount");
        assertThat(charged.path("currency_code").asText()).isEqualTo("USD");
        assertThat(charged.path("value").asText()).isEqualTo("45.00");
        String id = release(payment);
        sweepUntilFinal(id);
        var result = resultData(id);
        assertThat(result.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(result.path("currency").asText()).isEqualTo("USD");
        assertThat(result.path("amount").asLong()).isEqualTo(4500);
        assertThat(result.path("providerOperationReference").asText()).isNotBlank();
        assertThat(paymentStatus(payment)).isEqualTo("CAPTURED_HELD");
        var calls = PAYPAL.calls.stream().filter(c -> c.path().equals("/v1/payments/payouts")).toList();
        assertThat(calls).hasSize(1);
        var amount = json.readTree(calls.getFirst().body()).at("/items/0/amount");
        assertThat(amount.path("value").asText()).isEqualTo("45.00");
        assertThat(amount.path("currency").asText()).isEqualTo("USD");
    }

    @ParameterizedTest
    @CsvSource({"1143000,VND,CURRENCY_MISMATCH", "4499,USD,RELEASE_NOT_ALLOWED", "4501,USD,AMOUNT_EXCEEDS_CAPTURE"})
    void releaseRequiresExactCaptureBeforePayout(long amount, String currency, String failure) throws Exception {
        String id = release(heldVndBooking(), amount, currency);
        assertThat(resultData(id).path("failureCode").asText()).isEqualTo(failure);
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void releaseNeverFallsBackToTheRoomPriceWhenCaptureEvidenceIsIncomplete(boolean missingAmount) throws Exception {
        String payment = held();
        jdbc.update(missingAmount
                ? "UPDATE payment_transaction SET gateway_amount_minor=NULL WHERE payment_id=?::uuid"
                : "UPDATE payment_transaction SET gateway_currency=NULL WHERE payment_id=?::uuid", payment);
        assertThat(resultData(release(payment)).path("failureCode").asText()).isEqualTo("BINDING_MISMATCH");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void rejectsChangedBookingPriceEvenWhenReleaseMatchesCapture() throws Exception {
        String payment = heldVndBooking();
        BOOKING.bind(order, booking, payment, provider, 1143001, "VND", "APPROVED");
        assertThat(resultData(release(payment)).path("failureCode").asText()).isEqualTo("BINDING_MISMATCH");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void releasePaysOnlyRegisteredReceiverOnceThenSupportsFullRefund() throws Exception {
        String payment = held();
        String id = release(payment);
        assertThat(resultData(release(payment)).path("failureCode").asText()).isEqualTo("RELEASE_NOT_ALLOWED");
        sweepUntilFinal(id);
        assertThat(resultData(id).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(resultData(release(payment)).path("status").asText()).isEqualTo("FAILED");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isOne();
        var call = PAYPAL.calls.stream().filter(c -> c.path().equals("/v1/payments/payouts")).findFirst().orElseThrow();
        var body = json.readTree(call.body());
        assertThat(body.at("/sender_batch_header/sender_batch_id").asText()).isEqualTo("rs-release-" + id);
        assertThat(body.at("/items/0/sender_item_id").asText()).isEqualTo(id);
        assertThat(body.at("/items/0/receiver").asText()).isEqualTo("desk@hotel.example");
        String refund = "refund-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", payment, 4500)));
        assertThat(resultData(refund).path("status").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void aRefundPreventsAnySubsequentRelease() throws Exception {
        String payment = held();
        listener.onMessage(codec.encode(command("refund-" + UUID.randomUUID(), "REFUND", payment, 4500)));
        assertThat(resultData(release(payment)).path("failureCode").asText()).isEqualTo("RELEASE_SUPERSEDED_BY_REFUND");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void refundWaitsForSubmittedRelease() throws Exception {
        String payment = held();
        String id = release(payment);
        String refund = "refund-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", payment, 4500)));
        assertThat(results(refund)).isEmpty();
        sweepUntilFinal(id);
        sweepUntilFinal(refund);
        assertThat(paymentStatus(payment)).isEqualTo("REFUNDED");
    }

    // ------------------------------------------------------------------ RETURN_PAYOUT

    @Test
    void aRegisteredProviderReturnsThePaymentWithOnePayoutToThePayer(CapturedOutput output) throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(12000);
        // A payment stored before M2-40 has no payer: Payment reads it from the PayPal order once.
        jdbc.update("UPDATE payment_transaction SET payer_reference = NULL WHERE payment_id = ?::uuid", paymentId);
        BOOKING.bind(order, booking, paymentId, provider, 12000);
        String operation = "op-return-" + UUID.randomUUID();

        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 12000)));
        assertThat(operationStatus(operation)).as("PayPal accepted the batch; the item settles later")
                .isEqualTo("PENDING");
        sweepUntilFinal(operation);

        List<PayPalStub.Call> creates = PAYPAL.calls.stream()
                .filter(c -> c.method().equals("POST") && c.path().equals("/v1/payments/payouts")).toList();
        assertThat(creates).hasSize(1);
        JsonNode body = json.readTree(creates.get(0).body());
        assertThat(creates.get(0).requestId()).isEqualTo("cp-" + operation);
        assertThat(body.at("/sender_batch_header/sender_batch_id").asText()).isEqualTo("cp-" + operation);
        assertThat(body.at("/items/0/recipient_type").asText()).isEqualTo("PAYPAL_ID");
        assertThat(body.at("/items/0/receiver").asText()).isEqualTo(PayPalStub.payerOf(orderRef(paymentId)));
        assertThat(body.at("/items/0/amount/value").asText()).isEqualTo("120.00");
        assertThat(body.at("/items/0/amount/currency").asText()).isEqualTo("USD");
        assertThat(jdbc.queryForObject("SELECT payer_reference FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId)).isEqualTo(PayPalStub.payerOf(orderRef(paymentId)));

        JsonNode data = resultData(operation);
        assertThat(data.path("status").asText()).isEqualTo("SUCCEEDED");
        String batch = PAYPAL.batchBySender.get("cp-" + operation);
        assertThat(data.path("providerOperationReference").asText()).isEqualTo("ITEM-" + batch);
        assertThat(data.path("operation").asText()).isEqualTo("RETURN_PAYOUT");
        assertThat(data.path("sourceAccountOwner").asText()).isEqualTo("PP_PROVIDER_ACCOUNT");
        assertThat(paymentStatus(paymentId)).as("a return payout is not a refund of the capture")
                .isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isZero();
        singleResult(operation);
        assertThat(output.getAll()).doesNotContain(PayPalStub.PROVIDER_CLIENT_SECRET);
    }

    @Test
    void anUnregisteredOrDisabledProviderIsUnsupportedWithoutAPayout() throws Exception {
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String unregistered = "op-unreg-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(unregistered, "RETURN_PAYOUT", paymentId, 4500)));
        JsonNode data = resultData(unregistered);
        assertThat(data.path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(data.path("failureCode").asText()).isEqualTo("PROVIDER_ACCOUNT_NOT_REGISTERED");
        assertThat(data.path("providerOperationReference").isNull()).isTrue();

        registerReturnSource(provider);
        importFile(Map.of("platformCode", PLATFORM, "accounts", List.of(Map.of("providerId", provider,
                "gateway", "PAYPAL", "purpose", "RETURN_SOURCE", "status", "DISABLED"))));
        String disabled = "op-disabled-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(disabled, "RETURN_PAYOUT", paymentId, 4500)));
        assertThat(resultData(disabled).path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(resultData(disabled).path("failureCode").asText()).isEqualTo("PROVIDER_ACCOUNT_NOT_REGISTERED");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void aPayoutTimeoutIsUnknownAndIsReconciledWithTheSameBatchId() throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String operation = "op-timeout-" + UUID.randomUUID();
        PAYPAL.payout = "TIMEOUT";

        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 4500)));
        assertThat(operationStatus(operation)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(acks(operation).get(0).at("/payload/data/status").asText()).isEqualTo("PENDING");
        assertThat(results(operation)).as("not final").isEmpty();

        PAYPAL.payout = "SUCCESS";
        sweepUntilFinal(operation);
        assertThat(PAYPAL.batchBySender).as("one batch for the operation").containsKey("cp-" + operation);
        assertThat(PAYPAL.payoutBatches.keySet().stream()
                .filter(id -> PAYPAL.batchBySender.get("cp-" + operation).equals(id))).hasSize(1);
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().equals("/v1/payments/payouts"))
                .map(PayPalStub.Call::requestId).distinct()).containsExactly("cp-" + operation);
        assertThat(resultData(operation).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.count("GET", "/v1/payments/payouts/")).isGreaterThanOrEqualTo(1);
        singleResult(operation);

        // A failed item is final and keeps PayPal's error name.
        UUID order2 = UUID.randomUUID();
        order = order2;
        String payment2 = winner(4500);
        BOOKING.bind(order2, booking, payment2, provider, 4500);
        String failed = "op-payout-failed-" + UUID.randomUUID();
        PAYPAL.payout = "FAILED";
        listener.onMessage(codec.encode(command(failed, "RETURN_PAYOUT", payment2, 4500)));
        sweepUntilFinal(failed);
        assertThat(resultData(failed).path("status").asText()).isEqualTo("FAILED");
        assertThat(resultData(failed).path("failureCode").asText()).isEqualTo("RECEIVER_UNREGISTERED");
    }

    @Test
    void aFullRefundPayPalRefusedLetsANewRefundOrReturnPayoutReturnTheMoney() throws Exception {
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        PAYPAL.refund = "REFUND_FAILED_INSUFFICIENT_FUNDS"; // PayPal answers 422: definitive, no money moved
        String refused = "op-refused-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refused, "REFUND", paymentId, 4500)));
        assertThat(resultData(refused).path("status").asText()).isEqualTo("FAILED");
        assertThat(resultData(refused).path("failureCode").asText()).isEqualTo("REFUND_FAILED_INSUFFICIENT_FUNDS");
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUND_FAILED");

        PAYPAL.refund = "COMPLETED";
        String again = "op-refund-again-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(again, "REFUND", paymentId, 4500)));
        assertThat(resultData(again).path("status").asText()).as("PayPal is asked again").isEqualTo("SUCCEEDED");
        assertThat(paymentStatus(paymentId)).as("REFUND_FAILED → REFUND_PENDING → REFUNDED").isEqualTo("REFUNDED");
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId))
                .containsExactly("cp-" + refused, "cp-" + again);
        singleResult(refused);

        String third = "op-third-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(third, "REFUND", paymentId, 4500)));
        assertThat(resultData(third).path("failureCode").asText()).as("the money is back now")
                .isEqualTo("ALREADY_RETURNED");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isEqualTo(2);

        // M2-30: PayPal refused the rejection refund of another payment (a FAILED payment_refund row). A
        // RETURN_PAYOUT still runs, and the payment keeps its status because a payout is no refund of the capture.
        registerReturnSource(provider);
        order = UUID.randomUUID();
        String payment2 = winner(4500);
        BOOKING.bind(order, booking, payment2, provider, 4500);
        jdbc.update("""
                INSERT INTO payment_refund (operation_id, payment_id, order_id, amount_minor, currency, reason_code,
                    status, failure_code, completed_at)
                VALUES (?, ?::uuid, ?, 4500, 'USD', 'BOOKING_REJECTED', 'FAILED',
                    'REFUND_FAILED_INSUFFICIENT_FUNDS', now())
                """, "refund-" + order + "-v1", payment2, order);
        jdbc.update("UPDATE payment_transaction SET status = 'REFUND_FAILED' WHERE payment_id = ?::uuid", payment2);
        String payout = "op-return-after-refused-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(payout, "RETURN_PAYOUT", payment2, 4500)));
        sweepUntilFinal(payout);
        assertThat(resultData(payout).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isEqualTo(1);
        assertThat(paymentStatus(payment2)).isEqualTo("REFUND_FAILED");
    }

    @Test
    void aProviderAppWithoutPayoutsPermissionIsUnsupportedWithOneResult() throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        PAYPAL.payout = "FORBIDDEN";
        String operation = "op-forbidden-" + UUID.randomUUID();

        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 4500)));
        JsonNode data = resultData(operation);
        assertThat(data.path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(data.path("failureCode").asText()).isEqualTo("CAPABILITY_NOT_ENABLED");
        assertThat(data.path("providerOperationReference").isNull()).isTrue();
        assertThat(operationStatus(operation)).isEqualTo("UNSUPPORTED");
        Thread.sleep(250);
        sweep.reconcileOperations();
        singleResult(operation);
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isEqualTo(1);
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");

        // Nothing is left open, so PP's next choice (a REFUND under a new operationId) runs.
        String refund = "op-refund-after-403-" + UUID.randomUUID();
        listener.onMessage(codec.encode(command(refund, "REFUND", paymentId, 4500)));
        assertThat(resultData(refund).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(paymentStatus(paymentId)).isEqualTo("REFUNDED");
    }

    @Test
    void aRepeatedPayoutRefusedWithoutABatchLinkStaysUnknownUntilTheBatchIsRead() throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String operation = "op-repeat-" + UUID.randomUUID();
        PAYPAL.payout = "TIMEOUT"; // PayPal creates and pays the batch, but CP's read timeout fires first

        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 4500)));
        assertThat(operationStatus(operation)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");

        PAYPAL.payout = "SUCCESS";
        long posts = PAYPAL.count("POST", "/v1/payments/payouts");
        for (int refusal : new int[] {422, 403}) {
            PAYPAL.repeatRefusedStatus = refusal;
            sweepUntilPosted(++posts);
            assertThat(operationStatus(operation)).as("a " + refusal + " on a repeated POST is not definitive")
                    .isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
            assertThat(results(operation)).isEmpty();
        }

        PAYPAL.repeatRefusedStatus = 0;
        sweepUntilFinal(operation);
        JsonNode data = resultData(operation);
        assertThat(data.path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(data.path("providerOperationReference").asText())
                .isEqualTo("ITEM-" + PAYPAL.batchBySender.get("cp-" + operation));
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().equals("/v1/payments/payouts"))
                .map(PayPalStub.Call::requestId).distinct()).containsExactly("cp-" + operation);
        assertThat(PAYPAL.batchBySender.keySet().stream().filter(("cp-" + operation)::equals)).hasSize(1);
        assertThat(PAYPAL.count("GET", "/v1/payments/payouts/")).isGreaterThanOrEqualTo(1);
    }

    /** Review of #138, P3: a POST recorded by a worker that stopped before its answer counts as a repeat. */
    @Test
    void aPayoutPostLeftByAStoppedWorkerIsARepeatSoAnUnlinkedRefusalStaysOpen() throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String operation = "op-stopped-" + UUID.randomUUID();
        PAYPAL.payout = "TIMEOUT"; // the first POST reaches PayPal, which creates and pays the batch
        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 4500)));
        // The worker stopped before recording the answer: the row is still PENDING with psp_requested_at set.
        jdbc.update("UPDATE payment_operation SET status = 'PENDING', psp_batch_reference = NULL, lease_id = NULL, "
                + "lease_until = NULL WHERE operation_id = ?", operation);
        assertThat(jdbc.queryForObject("SELECT psp_requested_at IS NOT NULL FROM payment_operation "
                + "WHERE operation_id = ?", Boolean.class, operation)).isTrue();

        PAYPAL.payout = "SUCCESS";
        PAYPAL.repeatRefusedStatus = 403;
        long posts = PAYPAL.count("POST", "/v1/payments/payouts");
        sweepUntilPosted(posts + 1);
        assertThat(operationStatus(operation)).as("a 403 without a batch link on a repeated POST is not definitive")
                .isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(results(operation)).isEmpty();

        PAYPAL.repeatRefusedStatus = 0;
        sweepUntilFinal(operation);
        assertThat(resultData(operation).path("status").asText()).isEqualTo("SUCCEEDED");
        assertThat(results(operation)).hasSize(1);
        assertThat(PAYPAL.batchBySender.keySet().stream().filter(("cp-" + operation)::equals)).hasSize(1);
    }

    /** Review of #138, P3: no token for the provider app sends nothing, so the first real 403 stays definitive. */
    @Test
    void aMissingProviderTokenSendsNothingAndTheFirstRealPayoutRefusalStaysFinal() throws Exception {
        registerReturnSource(provider);
        String paymentId = winner(4500);
        BOOKING.bind(order, booking, paymentId, provider, 4500);
        String operation = "op-token-" + UUID.randomUUID();
        // Earlier tests cached this provider app's token; drop it so the adapter must ask PayPal again.
        @SuppressWarnings("unchecked")
        Map<String, ?> cached = (Map<String, ?>) org.springframework.test.util.ReflectionTestUtils.getField(
                payPalAdapter, "sourceTokens");
        cached.clear();
        PAYPAL.providerTokenFails = true;
        listener.onMessage(codec.encode(command(operation, "RETURN_PAYOUT", paymentId, 4500)));
        assertThat(jdbc.queryForObject("SELECT psp_requested_at IS NULL FROM payment_operation WHERE operation_id = ?",
                Boolean.class, operation)).as("no payout POST may have been sent").isTrue();
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
        assertThat(results(operation)).isEmpty();

        PAYPAL.providerTokenFails = false;
        PAYPAL.payout = "FORBIDDEN";
        sweepUntilFinal(operation);
        assertThat(resultData(operation).path("status").asText()).isEqualTo("UNSUPPORTED");
        assertThat(resultData(operation).path("failureCode").asText()).isEqualTo("CAPABILITY_NOT_ENABLED");
        assertThat(results(operation)).hasSize(1);
    }

    // ------------------------------------------------------------------ operations CP does not run

    @Test
    void voidReleasePayoutAndQueryAreUnsupportedAtOnce() throws Exception {
        String paymentId = winner(4500);
        Map<String, String> expected = new LinkedHashMap<>();
        expected.put("VOID", "NO_AUTHORIZATION");
        expected.put("RELEASE", "ESCROW_NOT_ENABLED");
        expected.put("PAYOUT", "ESCROW_NOT_ENABLED");
        expected.put("QUERY", "QUERY_NOT_SUPPORTED");
        for (var entry : expected.entrySet()) {
            String operation = "op-" + entry.getKey().toLowerCase() + "-" + UUID.randomUUID();
            listener.onMessage(codec.encode(command(operation, entry.getKey(), paymentId, 4500)));
            assertThat(acks(operation).get(0).at("/payload/data/status").asText()).isEqualTo("UNSUPPORTED");
            assertThat(acks(operation).get(0).at("/payload/data/failureCode").asText()).isEqualTo(entry.getValue());
            JsonNode data = resultData(operation);
            assertThat(data.path("status").asText()).isEqualTo("UNSUPPORTED");
            assertThat(data.path("failureCode").asText()).isEqualTo(entry.getValue());
            assertThat(data.path("providerOperationReference").isNull()).isTrue();
        }
        assertThat(BOOKING.calls).isEmpty();
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isZero();
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isZero();
    }

    @Test
    void anInvalidCommandIsAValidationErrorReply() throws Exception {
        String operation = "op-invalid-" + UUID.randomUUID();
        KafkaEnvelope<Map<String, Object>> request = command(operation, "REFUND", UUID.randomUUID().toString(), 100);
        request.payload().remove("originalCaptureReference");
        listener.onMessage(codec.encode(request));
        assertThat(acks(operation)).singleElement().satisfies(ack ->
                assertThat(ack.at("/payload/error/code").asText()).isEqualTo("VALIDATION_ERROR"));

        KafkaEnvelope<Map<String, Object>> floaty = command("op-float-" + UUID.randomUUID(), "REFUND",
                UUID.randomUUID().toString(), 100);
        floaty.payload().put("amount", Map.of("amount", 45.5, "currency", "USD"));
        listener.onMessage(codec.encode(floaty));
        assertThat(acks(floaty.payload().get("operationId").toString())).singleElement().satisfies(ack ->
                assertThat(ack.at("/payload/error/code").asText()).isEqualTo("VALIDATION_ERROR"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_operation WHERE operation_id IN (?, ?)",
                Integer.class, operation, floaty.payload().get("operationId"))).isZero();
    }

    // ------------------------------------------------------------------ provider account registry

    @Test
    void theLoaderIsIdempotentKeepsSecretsOutOfTheDatabaseAndMasksEverything(CapturedOutput output)
            throws Exception {
        String other = "p-payee-" + UUID.randomUUID().toString().substring(0, 6);
        Map<String, Object> file = Map.of("platformCode", PLATFORM, "accounts", List.of(
                Map.of("providerId", provider, "gateway", "PAYPAL", "purpose", "RETURN_SOURCE",
                        "data", Map.of("clientId", PayPalStub.PROVIDER_CLIENT_ID,
                                "clientSecret", PayPalStub.PROVIDER_CLIENT_SECRET)),
                Map.of("providerId", other, "gateway", "PAYPAL", "purpose", "RELEASE_PAYEE", "status", "ACTIVE",
                        "data", Map.of("receiver", "front-desk@hotel.example", "receiverType", "EMAIL"))));

        List<String> lines = importFile(file);
        assertThat(lines).containsExactly(
                PLATFORM + "/" + provider + "/PAYPAL/RETURN_SOURCE ACTIVE ****7Q2X",
                PLATFORM + "/" + other + "/PAYPAL/RELEASE_PAYEE ACTIVE ****mple");
        Map<String, Object> first = jdbc.queryForMap("SELECT * FROM provider_account WHERE pp_provider_id = ?",
                provider);
        assertThat(first).containsEntry("status", "ACTIVE").containsEntry("masked_reference", "7Q2X")
                .containsEntry("receiver", null).containsEntry("receiver_type", null);
        Path secret = SECRETS.resolve((String) first.get("secret_ref"));
        assertThat(Files.getPosixFilePermissions(secret))
                .containsExactlyInAnyOrder(PosixFilePermission.OWNER_READ, PosixFilePermission.OWNER_WRITE);
        assertThat(Files.readString(secret)).contains(PayPalStub.PROVIDER_CLIENT_SECRET);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_account p WHERE p::text LIKE ?",
                Integer.class, "%" + PayPalStub.PROVIDER_CLIENT_SECRET + "%")).as("no secret in payment_db").isZero();
        assertThat(jdbc.queryForObject("SELECT receiver FROM provider_account WHERE pp_provider_id = ?", String.class,
                other)).isEqualTo("front-desk@hotel.example");

        assertThat(importFile(file)).isEqualTo(lines);
        assertThat(jdbc.queryForMap("SELECT * FROM provider_account WHERE pp_provider_id = ?", provider))
                .as("the same file changes nothing").isEqualTo(first);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_account WHERE pp_provider_id IN (?, ?)",
                Integer.class, provider, other)).isEqualTo(2);

        // Removal keeps the row and its references.
        assertThat(importFile(Map.of("platformCode", PLATFORM, "accounts", List.of(Map.of("providerId", other,
                "gateway", "PAYPAL", "purpose", "RELEASE_PAYEE", "status", "DISABLED")))))
                .containsExactly(PLATFORM + "/" + other + "/PAYPAL/RELEASE_PAYEE DISABLED ****mple");

        // One bad entry refuses the whole file.
        String third = "p-bad-" + UUID.randomUUID().toString().substring(0, 6);
        assertThatThrownBy(() -> importFile(Map.of("platformCode", PLATFORM, "accounts", List.of(
                Map.of("providerId", third, "gateway", "PAYPAL", "purpose", "RETURN_SOURCE",
                        "data", Map.of("clientId", "abcd1234", "clientSecret", "s3cr3t-value")),
                Map.of("providerId", third, "gateway", "STRIPE", "purpose", "RELEASE_PAYEE")))))
                .isInstanceOf(ProviderAccountImporter.InvalidFile.class)
                .hasMessageNotContaining("s3cr3t-value");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM provider_account WHERE pp_provider_id = ?",
                Integer.class, third)).isZero();

        assertThat(output.getAll()).contains("****7Q2X").doesNotContain(PayPalStub.PROVIDER_CLIENT_SECRET)
                .doesNotContain("front-desk@hotel.example");
    }

    // ------------------------------------------------------------------ helpers

    private void registerReturnSource(String providerId) throws IOException {
        importFile(Map.of("platformCode", PLATFORM, "accounts", List.of(Map.of("providerId", providerId,
                "gateway", "PAYPAL", "purpose", "RETURN_SOURCE",
                "data", Map.of("clientId", PayPalStub.PROVIDER_CLIENT_ID,
                        "clientSecret", PayPalStub.PROVIDER_CLIENT_SECRET)))));
    }

    private List<String> importFile(Map<String, Object> content) throws IOException {
        Path file = Files.createTempFile("accounts", ".json");
        try {
            Files.writeString(file, json.writeValueAsString(content));
            return importer.importFile(file);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private KafkaEnvelope<Map<String, Object>> command(String operationId, String operation, String paymentId,
                                                       long amount) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("operationId", operationId);
        payload.put("idempotencyKey", "key-" + operationId);
        payload.put("orderId", order.toString());
        payload.put("bookingId", booking);
        payload.put("cpPaymentId", paymentId);
        payload.put("paymentProvider", "PAYPAL");
        payload.put("operation", operation);
        payload.put("sourceAccountOwner", "PP_PROVIDER_ACCOUNT");
        payload.put("providerId", provider);
        String captureRef = jdbc.query("SELECT psp_capture_reference FROM payment_transaction WHERE payment_id::text = ?",
                rs -> rs.next() ? rs.getString(1) : "CAP-UNKNOWN", paymentId);
        payload.put("originalCaptureReference", captureRef);
        payload.put("amount", Map.of("amount", amount, "currency", "USD"));
        payload.put("reasonCode", "PROVIDER_CANCELLED");
        return KafkaEnvelope.request("payment.operation.request", "corr-" + operationId, payload);
    }

    private void sweepUntilFinal(String operationId) throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            if (Set.of("SUCCEEDED", "FAILED", "UNSUPPORTED").contains(operationStatus(operationId))) {
                return;
            }
            Thread.sleep(150);
            sweep.reconcileOperations();
        }
        throw new AssertionError("operation " + operationId + " is still " + operationStatus(operationId));
    }

    private void sweepUntilPosted(long payoutPosts) throws InterruptedException {
        for (int i = 0; i < 50 && PAYPAL.count("POST", "/v1/payments/payouts") < payoutPosts; i++) {
            Thread.sleep(150);
            sweep.reconcileOperations();
        }
        assertThat(PAYPAL.count("POST", "/v1/payments/payouts")).isEqualTo(payoutPosts);
    }

    private String winner(long amount) throws Exception {
        String body = json.writeValueAsString(Map.of("orderId", order, "customerId", customer,
                "attemptKey", "booking-" + order + "-attempt-1", "purpose", "BOOKING", "paymentProvider", "PAYPAL",
                "amount", Map.of("amount", amount, "currency", "USD"), "payBy", "2099-01-01T00:00:00Z"));
        String created = mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        String paymentId = json.readTree(created).path("cpPaymentId").asText();
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(paymentId)))
                .andExpect(status().isSeeOther());
        assertThat(paymentStatus(paymentId)).isEqualTo("SUCCEEDED");
        PAYPAL.calls.clear();
        return paymentId;
    }

    private String orderRef(String paymentId) {
        return jdbc.queryForObject("SELECT psp_order_reference FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId);
    }

    private String paymentStatus(String paymentId) {
        return jdbc.queryForObject("SELECT status FROM payment_transaction WHERE payment_id = ?::uuid", String.class,
                paymentId);
    }

    private String operationStatus(String operationId) {
        return jdbc.queryForObject("SELECT status FROM payment_operation WHERE operation_id = ?", String.class,
                operationId);
    }

    private List<JsonNode> acks(String key) {
        return outbox(ACK_TOPIC, key);
    }

    private List<JsonNode> results(String key) {
        return outbox(RESULT_TOPIC, key);
    }

    private JsonNode singleResult(String operationId) {
        List<JsonNode> results = results(operationId);
        assertThat(results).as("exactly one CP-05 for " + operationId).hasSize(1);
        return results.get(0);
    }

    private JsonNode resultData(String operationId) {
        return singleResult(operationId).path("payload");
    }

    private List<JsonNode> outbox(String topic, String key) {
        return jdbc.queryForList("SELECT envelope::text FROM outbox_event WHERE topic = ? AND message_key = ? ORDER BY id",
                String.class, topic, key).stream().map(this::tree).toList();
    }

    private JsonNode tree(String body) {
        try {
            return json.readTree(body);
        } catch (IOException unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }
}
