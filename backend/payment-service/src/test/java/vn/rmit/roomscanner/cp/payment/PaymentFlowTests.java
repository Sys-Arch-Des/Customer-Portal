package vn.rmit.roomscanner.cp.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.service.SettlementService;

/**
 * M2-19 end to end inside Payment: PostgreSQL from {@code init-shared.sh}, a local PayPal stub and the real
 * controllers. Covers the internal Booking call, HTTP-28, HTTP-29, the PayPal return and cancel links and the
 * verified webhook.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cp.messaging.outbox.relay-enabled=false",
        "cp.payment.frontend-base-url=https://app.example",
        "cp.payment.callback-base-url=https://app.example",
        "cp.payment.expiry-sweep=1h",
        "cp.payment.capture-margin=200ms",
        "cp.payment.paypal.client-id=" + PayPalStub.CLIENT_ID,
        "cp.payment.paypal.client-secret=" + PayPalStub.CLIENT_SECRET,
        "cp.payment.paypal.webhook-id=" + PayPalStub.WEBHOOK_ID,
        "cp.payment.paypal.read-timeout=1s",
        "cp.payment.paypal.connect-timeout=1s"})
class PaymentFlowTests {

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

    static {
        try {
            PAYPAL = new PayPalStub();
        } catch (java.io.IOException failure) {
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
    }

    static final BookingStub BOOKING = new BookingStub();

    @AfterAll
    static void stopPayPal() {
        PAYPAL.stop();
        BOOKING.server.stop(0);
    }

    /** Plays Booking's {@code GET /internal/v1/booking-quotes/{quoteId}?customerId=}. */
    static final class BookingStub {
        record Stored(UUID customerId, String body) {
        }

        final com.sun.net.httpserver.HttpServer server;
        final java.util.Map<String, Stored> quotes = new java.util.concurrent.ConcurrentHashMap<>();
        volatile int status = 200;

        BookingStub() {
            try {
                server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("localhost", 0), 0);
            } catch (java.io.IOException failure) {
                throw new IllegalStateException(failure);
            }
            server.createContext("/internal/v1/booking-quotes/", exchange -> {
                String quoteId = exchange.getRequestURI().getPath().substring("/internal/v1/booking-quotes/".length());
                String query = exchange.getRequestURI().getQuery();
                String customerId = query == null ? "" : query.replace("customerId=", "");
                Stored stored = quotes.get(quoteId);
                int code = status != 200 ? status
                        : stored == null || !stored.customerId().toString().equals(customerId) ? 404 : 200;
                String body = code == 200 ? stored.body()
                        : "{\"error\":{\"code\":\"" + (code == 404 ? "QUOTE_NOT_FOUND" : "UNAVAILABLE") + "\"}}";
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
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

        void put(String quoteId, UUID customerId, String holdStatus, long total, String currency, Instant expiresAt) {
            quotes.put(quoteId, new Stored(customerId, """
                    {"quoteId":"%s","holdStatus":"%s","totalAmount":{"amount":%d,"currency":"%s"},"expiresAt":"%s"}"""
                    .formatted(quoteId, holdStatus, total, currency, expiresAt)));
        }
    }

    @Autowired
    private MockMvc mvc;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private SettlementService settlement;

    @Autowired
    private javax.sql.DataSource dataSource;

    @Autowired
    private vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter payPalAdapter;

    @Autowired
    private vn.rmit.roomscanner.cp.payment.repository.PaymentRepository paymentRepository;

    @Autowired
    private vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter outboxWriter;

    @Autowired
    private org.springframework.transaction.support.TransactionTemplate transactionTemplate;

    @Autowired
    private vn.rmit.roomscanner.cp.payment.config.PaymentProperties paymentProperties;

    @Autowired
    @org.springframework.beans.factory.annotation.Qualifier("paypalRestClient")
    private org.springframework.web.client.RestClient paypalRestClient;

    private UUID customer;
    private UUID order;

    @BeforeEach
    void freshOrder() {
        PAYPAL.reset();
        BOOKING.status = 200;
        customer = UUID.randomUUID();
        order = UUID.randomUUID();
    }

    // ------------------------------------------------------------------ HTTP-28

    @Test
    void bookingProvidersArePricedFromTheCustomersOwnQuote() throws Exception {
        BOOKING.put("q-ten", customer, "HELD", 1000, "USD", Instant.now().plusSeconds(600));
        BOOKING.put("q-cents", customer, "HELD", 99, "USD", Instant.now().plusSeconds(600));
        BOOKING.put("q-vnd", customer, "HELD", 250000, "VND", Instant.now().plusSeconds(600));
        BOOKING.put("q-gone", customer, "RELEASED", 1000, "USD", Instant.now().plusSeconds(600));

        // Two live quotes of one customer are priced separately (D23).
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-ten&country=VN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].provider").value("PAYPAL"))
                .andExpect(jsonPath("$.data.items[0].available").value(true))
                .andExpect(jsonPath("$.data.items[0].supportedCurrencies[0]").value("USD"))
                .andExpect(jsonPath("$.data.items[0].capabilities", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].capabilities[0]").value("PAY_NOW"))
                .andExpect(jsonPath("$.data.unavailableReason").isEmpty());
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-cents&currency=USD")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("AMOUNT_BELOW_MINIMUM"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-vnd")))
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("CURRENCY_NOT_SUPPORTED"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-ten&country=SG")))
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("COUNTRY_NOT_SUPPORTED"));

        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-gone")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("QUOTE_EXPIRED"));
        mvc.perform(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-ten")
                        .header("X-User-Id", UUID.randomUUID().toString()).header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("QUOTE_NOT_FOUND"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&currency=USD")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("quoteId"));

        BOOKING.status = 503;
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-ten")))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(jsonPath("$.error.code").value("BOOKING_TEMPORARILY_UNAVAILABLE"));
    }

    @Test
    void membershipProvidersUseTheCurrencyAndNoQuote() throws Exception {
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=MEMBERSHIP&currency=USD&country=TH")))
                .andExpect(jsonPath("$.data.items", hasSize(1)));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=MEMBERSHIP&currency=VND")))
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("CURRENCY_NOT_SUPPORTED"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=MEMBERSHIP&currency=USD&quoteId=q-1")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("quoteId"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=GIFT&currency=USD")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("purpose"));
        mvc.perform(get("/api/v1/payments/providers?purpose=MEMBERSHIP&currency=USD"))
                .andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ Booking → Payment

    @Test
    void bookingCheckoutOpensOnePayPalOrderPerAttemptKey() throws Exception {
        JsonNode first = checkout(4500, "USD").andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentProvider").value("PAYPAL"))
                .andExpect(jsonPath("$.paymentStatus").value("PAYER_ACTION_REQUIRED"))
                .andReturn().getResponse().getContentAsString().transform(this::tree);
        String paymentId = first.path("cpPaymentId").asText();
        assertThat(first.path("checkoutUrl").asText()).startsWith("https://www.sandbox.paypal.com/checkoutnow?token=");

        PayPalStub.Call create = PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                .findFirst().orElseThrow();
        assertThat(create.requestId()).isEqualTo("cp-" + paymentId + "-create");
        JsonNode body = tree(create.body());
        assertThat(body.path("intent").asText()).isEqualTo("CAPTURE");
        assertThat(body.at("/purchase_units/0/amount/value").asText()).isEqualTo("45.00");
        assertThat(body.at("/purchase_units/0/amount/currency_code").asText()).isEqualTo("USD");
        assertThat(body.at("/purchase_units/0/custom_id").asText()).isEqualTo(order.toString());
        assertThat(body.at("/payment_source/paypal/experience_context/return_url").asText())
                .isEqualTo("https://app.example/api/v1/payment-callbacks/paypal/return");
        assertThat(body.at("/payment_source/paypal/experience_context/cancel_url").asText())
                .isEqualTo("https://app.example/api/v1/payment-callbacks/paypal/cancel");

        // Booking retries HTTP-19 with the same key: same attempt, no second PayPal order.
        checkout(4500, "USD").andExpect(status().isCreated())
                .andExpect(jsonPath("$.cpPaymentId").value(paymentId))
                .andExpect(jsonPath("$.checkoutUrl").value(first.path("checkoutUrl").asText()));
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isEqualTo(1);

        checkout(5000, "USD").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
        checkout(order, "booking-other-key", 4500, "USD", Instant.now().plus(10, ChronoUnit.MINUTES), "PAYPAL")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ATTEMPT_IN_PROGRESS"));
    }

    @Test
    void unsupportedCheckoutsAreRefusedBeforePayPal() throws Exception {
        checkout(99, "USD").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("AMOUNT_BELOW_MINIMUM"));
        checkout(4500, "EUR").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("CURRENCY_NOT_SUPPORTED"));
        checkout(order, key(), 4500, "USD", Instant.now().plus(10, ChronoUnit.MINUTES), "VNPAY")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_PROVIDER_NOT_SUPPORTED"));
        checkout(order, key(), 4500, "USD", Instant.now().minusSeconds(1), "PAYPAL")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("QUOTE_EXPIRED"));
        mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderId\":\"" + order + "\",\"customerId\":\"" + customer
                                + "\",\"attemptKey\":\"" + key() + "\",\"purpose\":\"BOOKING\","
                                + "\"paymentProvider\":\"PAYPAL\",\"amount\":{\"amount\":45.5,\"currency\":\"USD\"},"
                                + "\"payBy\":\"" + Instant.now().plusSeconds(600) + "\"}"))
                .andExpect(status().isBadRequest());
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isZero();
    }

    @Test
    void aPayPalOutageLeavesTheAttemptRetryableWithTheSameRequestId() throws Exception {
        PAYPAL.createStatus = 503;
        checkout(4500, "USD").andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "10"))
                .andExpect(jsonPath("$.error.code").value("PAYMENT_PROVIDER_UNAVAILABLE"))
                .andExpect(jsonPath("$.error.retryable").value(true));
        assertThat(statusOf(order)).isEqualTo("CREATED");

        PAYPAL.createStatus = 201;
        checkout(4500, "USD").andExpect(status().isCreated())
                .andExpect(jsonPath("$.paymentStatus").value("PAYER_ACTION_REQUIRED"));
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                .map(PayPalStub.Call::requestId).distinct()).hasSize(1);
    }

    @Test
    void aRefusedPayPalOrderIsADefinitiveRefusal() throws Exception {
        PAYPAL.createStatus = 422;
        checkout(4500, "USD").andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_PROVIDER_REJECTED"));
        assertThat(statusOf(order)).isEqualTo("FAILED");
        assertThat(jdbc.queryForObject("SELECT failure_code FROM payment_transaction WHERE purpose_ref_id = ?",
                String.class, order)).isEqualTo("PAYEE_ACCOUNT_RESTRICTED");
        // Replayed for the same key.
        checkout(4500, "USD").andExpect(status().isUnprocessableEntity());
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isEqualTo(1);
    }

    // ------------------------------------------------------------------ return, HTTP-29, winner event

    @Test
    void theReturnCapturesServerSideAndHandsTheWinnerToBooking() throws Exception {
        String paymentId = openCheckout();
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(paymentId) + "&PayerID=BUYER1"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "https://app.example/payments/" + paymentId));

        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture"))
                .map(PayPalStub.Call::requestId)).containsExactly("cp-" + paymentId + "-capture");
        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId);
        assertThat(row).containsEntry("status", "SUCCEEDED").containsEntry("winner", true)
                .containsEntry("psp_capture_reference", "CAP-" + orderRef(paymentId))
                .containsEntry("gateway_amount_minor", 4500L);

        JsonNode event = tree(jdbc.queryForObject("""
                SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.payment.events' AND message_key = ?""",
                String.class, order.toString()));
        assertThat(event.path("type").asText()).isEqualTo("payment.attempt.succeeded");
        assertThat(event.at("/payload/paymentId").asText()).isEqualTo(paymentId);
        assertThat(event.at("/payload/purposeRefId").asText()).isEqualTo(order.toString());
        assertThat(event.at("/payload/captureReference").asText()).isEqualTo("CAP-" + orderRef(paymentId));
        assertThat(event.at("/payload/paymentStatus").asText()).isEqualTo("SUCCEEDED");
        assertThat(event.at("/payload/amount/amount").asLong()).isEqualTo(4500);

        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.data.businessType").value("BOOKING"))
                .andExpect(jsonPath("$.data.businessId").value(order.toString()))
                .andExpect(jsonPath("$.data.provider").value("PAYPAL"))
                .andExpect(jsonPath("$.data.baseAmount.amount").value(4500))
                .andExpect(jsonPath("$.data.gatewayAmount.currency").value("USD"))
                .andExpect(jsonPath("$.data.capturedAt").value("2026-12-19T05:00:00Z"))
                .andExpect(jsonPath("$.data.failureCode").doesNotExist())
                .andExpect(jsonPath("$.data.checkoutUrl").isEmpty());
        mvc.perform(get("/api/v1/payments/" + paymentId).header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Role", "CUSTOMER"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_NOT_FOUND"));

        // A second return (reload) settles nothing again.
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(paymentId)))
                .andExpect(status().isSeeOther());
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE message_key = ?", Integer.class,
                order.toString())).isEqualTo(1);
        checkout(4500, "USD").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
    }

    @Test
    void aDeclinedPaymentShowsItsExactCause() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(paymentId);

        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value("INSTRUMENT_DECLINED"))
                .andExpect(jsonPath("$.data.failureMessage")
                        .value("PayPal declined the selected card or account. Try again with another one."));
        assertThat(outboxEvents()).isZero();

        UUID otherOrder = UUID.randomUUID();
        order = otherOrder;
        String declined = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.DECLINED;
        returnFromPayPal(declined);
        mvc.perform(asCustomer(get("/api/v1/payments/" + declined)))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value("CAPTURE_DECLINED"));
    }

    @Test
    void aCaptureTimeoutIsNeverReadAsSuccessAndAVerifiedWebhookSettlesIt() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.SLOW_COMPLETED;
        returnFromPayPal(paymentId);

        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(outboxEvents()).isZero();
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("UNKNOWN_REQUIRES_RECONCILIATION"));

        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.COMPLETED", captureResource(paymentId),
                PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(outboxEvents()).isEqualTo(1);
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture"))
                .map(PayPalStub.Call::requestId).distinct()).containsExactly("cp-" + paymentId + "-capture");
    }

    @Test
    void aWebhookCountsOnlyWithAValidSignatureAndOnlyOnce() throws Exception {
        String paymentId = openCheckout();
        String approved = "{\"id\":\"" + orderRef(paymentId) + "\",\"status\":\"APPROVED\"}";

        webhook("WH-EVT-FORGED", "CHECKOUT.ORDER.APPROVED", approved, "forged")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.code").value("WEBHOOK_SIGNATURE_INVALID"));
        mvc.perform(post("/api/v1/payment-callbacks/paypal/webhook").contentType(MediaType.APPLICATION_JSON)
                        .content(event("WH-EVT-NOHEADERS", "CHECKOUT.ORDER.APPROVED", approved)))
                .andExpect(status().isBadRequest());
        assertThat(statusOf(order)).isEqualTo("PAYER_ACTION_REQUIRED");
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isZero();

        String eventId = "WH-EVT-" + UUID.randomUUID();
        webhook(eventId, "CHECKOUT.ORDER.APPROVED", approved, PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        webhook(eventId, "CHECKOUT.ORDER.APPROVED", approved, PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT processed_at IS NOT NULL FROM payment_gateway_event WHERE event_id = ?",
                Boolean.class, eventId)).isTrue();
    }

    @Test
    void aPendingCaptureWaitsForPayPalAndSettlesFromAVerifiedWebhook() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");
        assertThat(outboxEvents()).isZero();

        PAYPAL.settleCapture("CAP-" + orderRef(paymentId), "DECLINED");
        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.DENIED", captureResource(paymentId),
                PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());
        assertThat(statusOf(order)).isEqualTo("FAILED");
        assertThat(PAYPAL.count("GET", "/v2/payments/captures/CAP-" + orderRef(paymentId))).isEqualTo(1);
    }

    @Test
    void cancellingOnPayPalClosesTheAttemptWithoutCharging() throws Exception {
        String paymentId = openCheckout();
        mvc.perform(get("/api/v1/payment-callbacks/paypal/cancel?token=" + orderRef(paymentId)))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "https://app.example/payments/" + paymentId));
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value("PAYER_CANCELLED"));

        // Approving the old PayPal tab later captures nothing.
        webhook("WH-EVT-" + UUID.randomUUID(), "CHECKOUT.ORDER.APPROVED",
                "{\"id\":\"" + orderRef(paymentId) + "\"}", PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());
        returnFromPayPal(paymentId);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isZero();
        assertThat(statusOf(order)).isEqualTo("FAILED");
    }

    @Test
    void nothingIsCapturedAfterTheHoldEnds() throws Exception {
        String paymentId = openCheckout();
        jdbc.update("UPDATE payment_transaction SET pay_by = now() - interval '1 second' WHERE payment_id = ?::uuid",
                paymentId);
        returnFromPayPal(paymentId);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isZero();
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("EXPIRED"))
                .andExpect(jsonPath("$.data.failureCode").value("CHECKOUT_EXPIRED"));

        order = UUID.randomUUID();
        String unapproved = openCheckout();
        jdbc.update("UPDATE payment_transaction SET pay_by = now() - interval '1 second' WHERE payment_id = ?::uuid",
                unapproved);
        assertThat(settlement.expireUnapproved()).isGreaterThanOrEqualTo(1);
        assertThat(statusOf(order)).isEqualTo("EXPIRED");
    }

    @Test
    void aCaptureThatNeverReachedPayPalIsNotSentAgainAfterTheHoldEnds() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.ERROR;
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        String capturePath = "/v2/checkout/orders/" + orderRef(paymentId) + "/capture";
        assertThat(PAYPAL.count("POST", capturePath)).isEqualTo(1);

        expireHold(paymentId);
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        returnFromPayPal(paymentId);
        webhook("WH-EVT-" + UUID.randomUUID(), "CHECKOUT.ORDER.APPROVED",
                "{\"id\":\"" + orderRef(paymentId) + "\"}", PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());

        assertThat(PAYPAL.count("POST", capturePath)).as("no first charge after the hold").isEqualTo(1);
        assertThat(PAYPAL.count("GET", "/v2/checkout/orders/" + orderRef(paymentId))).isGreaterThanOrEqualTo(1);
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("UNKNOWN_REQUIRES_RECONCILIATION"))
                .andExpect(jsonPath("$.data.failureCode").value("HOLD_ENDED_BEFORE_CAPTURE"));
        assertThat(outboxEvents()).isZero();

        // A capture requested just before a crash is also only read after the hold ends.
        order = UUID.randomUUID();
        String crashed = openCheckout();
        jdbc.update("UPDATE payment_transaction SET capture_requested_at = now() WHERE payment_id = ?::uuid", crashed);
        expireHold(crashed);
        returnFromPayPal(crashed);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(crashed) + "/capture")).isZero();
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
    }

    @Test
    void aHoldThatEndsDuringTheOAuthRefreshSendsNoCapture() throws Exception {
        String paymentId = openCheckout();
        String capturePath = "/v2/checkout/orders/" + orderRef(paymentId) + "/capture";
        // The callback is on time, but the token must be refreshed and PayPal's OAuth answers slowly.
        jdbc.update("UPDATE payment_transaction SET pay_by = now() + interval '600 milliseconds' "
                + "WHERE payment_id = ?::uuid", paymentId);
        forceTokenRefresh();
        PAYPAL.tokenDelayMillis = 800;

        returnFromPayPal(paymentId);

        assertThat(PAYPAL.count("POST", capturePath)).as("no capture after the deadline").isZero();
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("EXPIRED"))
                .andExpect(jsonPath("$.data.failureCode").value("CHECKOUT_EXPIRED"));
        assertThat(outboxEvents()).isZero();

        // A retry of an earlier unconfirmed capture is not sent either: CP only reads the order.
        order = UUID.randomUUID();
        String retried = openCheckout();
        String retriedPath = "/v2/checkout/orders/" + orderRef(retried) + "/capture";
        PAYPAL.capture = PayPalStub.Capture.ERROR;
        returnFromPayPal(retried);
        assertThat(PAYPAL.count("POST", retriedPath)).isEqualTo(1);
        jdbc.update("UPDATE payment_transaction SET pay_by = now() + interval '600 milliseconds' "
                + "WHERE payment_id = ?::uuid", retried);
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        forceTokenRefresh();
        PAYPAL.tokenDelayMillis = 800;

        returnFromPayPal(retried);

        assertThat(PAYPAL.count("POST", retriedPath)).as("no second capture POST").isEqualTo(1);
        assertThat(PAYPAL.count("GET", "/v2/checkout/orders/" + orderRef(retried))).isEqualTo(1);
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(outboxEvents()).isZero();
    }

    @Test
    void twoWorkersNeverOverlapACaptureAndAnExpiryCannotHideACharge() throws Exception {
        String paymentId = openCheckout();
        UUID id = UUID.fromString(paymentId);
        String capturePath = "/v2/checkout/orders/" + orderRef(paymentId) + "/capture";
        // Worker A has no token yet and PayPal's OAuth is slow; worker B (the Spring bean) has a cached token.
        SettlementService workerA = new SettlementService(paymentRepository,
                new vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry(List.of(new vn.rmit.roomscanner.cp.payment.psp
                        .PayPalAdapter(paypalRestClient, json, paymentProperties, java.time.Clock.systemUTC())),
                        paymentProperties), outboxWriter, transactionTemplate, java.time.Clock.systemUTC(),
                paymentProperties);
        jdbc.update("UPDATE payment_transaction SET pay_by = now() + interval '1 second' WHERE payment_id = ?::uuid",
                paymentId);
        PAYPAL.tokenDelayMillis = 900;

        java.util.concurrent.CompletableFuture<SettlementService.Outcome> a =
                java.util.concurrent.CompletableFuture.supplyAsync(() -> workerA.settle(id));
        waitUntilLeased(paymentId);
        SettlementService.Outcome b = settlement.settle(id);

        assertThat(b.resolved()).as("B waits for A's lease").isFalse();
        assertThat(PAYPAL.count("POST", capturePath)).as("B sends nothing while A holds the lease").isZero();
        SettlementService.Outcome outcome = a.get(5, java.util.concurrent.TimeUnit.SECONDS);
        assertThat(outcome.payment().status().name()).isEqualTo("EXPIRED");
        assertThat(PAYPAL.count("POST", capturePath)).as("no capture was ever sent, so EXPIRED is true").isZero();
        assertThat(outboxEvents()).isZero();
        assertThat(jdbc.queryForObject("SELECT capture_lease_id IS NULL FROM payment_transaction WHERE payment_id = ?::uuid",
                Boolean.class, paymentId)).isTrue();
    }

    @Test
    void aLeaseLeftByACrashedWorkerLapsesAndTheRetryIsVerified() throws Exception {
        String paymentId = openCheckout();
        jdbc.update("""
                UPDATE payment_transaction SET capture_requested_at = now(), capture_lease_id = gen_random_uuid(),
                    capture_lease_until = now() + interval '30 seconds' WHERE payment_id = ?::uuid""", paymentId);
        returnFromPayPal(paymentId);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture"))
                .as("a live lease blocks other senders").isZero();
        assertThat(statusOf(order)).isEqualTo("PAYER_ACTION_REQUIRED");

        jdbc.update("UPDATE payment_transaction SET capture_lease_until = now() - interval '1 second' "
                + "WHERE payment_id = ?::uuid", paymentId);
        returnFromPayPal(paymentId);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isEqualTo(1);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE purpose_ref_id = ? AND winner",
                Integer.class, order)).isEqualTo(1);
        assertThat(outboxEvents()).isEqualTo(1);
    }

    @Test
    void aChargeTakenBeforeTheHoldEndedIsStillVerifiedAfterIt() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.SLOW_COMPLETED;
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");

        expireHold(paymentId);
        returnFromPayPal(paymentId);

        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture")).isEqualTo(1);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(outboxEvents()).isEqualTo(1);
    }

    @Test
    void aNewAttemptWaitsForAWinnerBeingRecordedAndThenRefuses() throws Exception {
        String first = openCheckout();
        long ordersBefore = PAYPAL.count("POST", "/v2/checkout/orders");
        java.util.concurrent.CompletableFuture<String> second;
        try (java.sql.Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (var lock = connection.prepareStatement("SELECT pg_advisory_xact_lock(hashtext(?))")) {
                lock.setString(1, vn.rmit.roomscanner.cp.payment.repository.PaymentRepository.orderLockKey(
                        vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose.BOOKING, order));
                lock.execute();
            }
            // B starts a new attempt for the same order while the winner is being written.
            second = java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return checkout(order, "booking-" + order + "-attempt-2", 4500, "USD",
                            Instant.parse("2099-01-01T00:00:00Z"), "PAYPAL").andReturn().getResponse().getContentAsString();
                } catch (Exception failure) {
                    throw new IllegalStateException(failure);
                }
            });
            waitForAdvisoryWaiter();
            try (var win = connection.prepareStatement("""
                    UPDATE payment_transaction SET status = 'SUCCEEDED', winner = true, psp_capture_reference = 'CAP-X',
                        captured_at = now() WHERE payment_id = ?::uuid""")) {
                win.setString(1, first);
                win.executeUpdate();
            }
            connection.commit();
        }
        assertThat(second.get(10, java.util.concurrent.TimeUnit.SECONDS)).contains("PAYMENT_ALREADY_SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE purpose_ref_id = ?",
                Integer.class, order)).as("no second attempt row").isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).as("no second PayPal order").isEqualTo(ordersBefore);
        checkout(order, "booking-" + order + "-attempt-3", 4500, "USD", Instant.parse("2099-01-01T00:00:00Z"),
                "PAYPAL").andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
    }

    @Test
    void aFinalCaptureWebhookStaysRetryableWhilePayPalStillShowsPending() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");

        String eventId = "WH-EVT-" + UUID.randomUUID();
        webhook(eventId, "PAYMENT.CAPTURE.COMPLETED", captureResource(paymentId), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isServiceUnavailable());
        assertThat(jdbc.queryForObject("SELECT processed_at IS NULL FROM payment_gateway_event WHERE event_id = ?",
                Boolean.class, eventId)).isTrue();

        PAYPAL.settleCapture("CAP-" + orderRef(paymentId), "COMPLETED");
        webhook(eventId, "PAYMENT.CAPTURE.COMPLETED", captureResource(paymentId), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE purpose_ref_id = ? AND winner",
                Integer.class, order)).isEqualTo(1);
        assertThat(outboxEvents()).isEqualTo(1);
    }

    @Test
    void anUnknownReturnTokenStillLandsOnTheSpa() throws Exception {
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=NOT-OURS"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "https://app.example/payments/unknown"));
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/NOT-OURS")).isZero();
    }

    // ------------------------------------------------------------------ helpers

    private String openCheckout() throws Exception {
        MvcResult result = checkout(4500, "USD").andExpect(status().isCreated()).andReturn();
        return tree(result.getResponse().getContentAsString()).path("cpPaymentId").asText();
    }

    private void waitUntilLeased(String paymentId) throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT capture_lease_id IS NOT NULL FROM payment_transaction "
                    + "WHERE payment_id = ?::uuid", Boolean.class, paymentId))) {
                return;
            }
            Thread.sleep(20);
        }
        throw new AssertionError("worker A never took the capture lease");
    }

    /** Makes the adapter's next PayPal call fetch a new OAuth token. */
    private void forceTokenRefresh() {
        org.springframework.test.util.ReflectionTestUtils.setField(payPalAdapter, "tokenExpiresAt", Instant.EPOCH);
    }

    private void expireHold(String paymentId) {
        jdbc.update("UPDATE payment_transaction SET pay_by = now() - interval '1 second' WHERE payment_id = ?::uuid",
                paymentId);
    }

    // ------------------------------------------------------------------ M2-30 refund after PP rejection

    @Test
    void aRejectedBookingIsRefundedOnceWithTheSameRequestId() throws Exception {
        String paymentId = winner();
        String operation = "refund-" + order + "-v1";

        PAYPAL.refund = "ERROR";
        refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));
        assertThat(statusOf(order)).as("not final until PayPal answers").isEqualTo("REFUND_PENDING");

        PAYPAL.refund = "COMPLETED";
        refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.refundReference").value("REF-CAP-" + orderRef(paymentId)));
        refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));

        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId)
                .distinct()).containsExactly("cp-" + operation);
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).as("a final refund is not asked again")
                .isEqualTo(2);
        assertThat(statusOf(order)).isEqualTo("REFUNDED");
        assertThat(jdbc.queryForMap("SELECT status, attempt_count FROM payment_refund WHERE operation_id = ?",
                operation)).containsEntry("status", "SUCCEEDED").containsEntry("attempt_count", 2);
    }

    @Test
    void onlyTheFullWinnerOfTheSameOrderCanBeRefundedUnderOneOperation() throws Exception {
        String paymentId = winner();
        refund(paymentId, "refund-" + order + "-v1", UUID.randomUUID(), 4500).andExpect(status().isNotFound());
        refund(paymentId, "refund-" + order + "-v1", order, 100).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("REFUND_AMOUNT_MISMATCH"));
        refund(paymentId, "refund-" + order + "-v1", order, 4500).andExpect(status().isOk());
        refund(paymentId, "refund-" + order + "-v2", order, 4500).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isEqualTo(1);
    }

    @Test
    void aRefundPayPalIsStillProcessingStaysPendingAndCompletesOnTheNextCall() throws Exception {
        String paymentId = winner();
        String operation = "refund-" + order + "-v1";
        for (String issue : new String[] {"IN_PROGRESS", "PREVIOUS_REQUEST_IN_PROGRESS"}) {
            PAYPAL.refund = issue; // 409 RESOURCE_CONFLICT, then the same issue code answered with 422
            refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("PENDING"));
            assertThat(statusOf(order)).as(issue + " is not a final answer").isEqualTo("REFUND_PENDING");
        }
        PAYPAL.refund = "COMPLETED";
        refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId)
                .distinct()).containsExactly("cp-" + operation);
        assertThat(statusOf(order)).isEqualTo("REFUNDED");
    }

    @Test
    void aRefusedRefundIsFinalAndShowsPayPalsReason() throws Exception {
        String paymentId = winner();
        PAYPAL.refund = "REFUND_FAILED_INSUFFICIENT_FUNDS";
        refund(paymentId, "refund-" + order + "-v1", order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureCode").value("REFUND_FAILED_INSUFFICIENT_FUNDS"));
        assertThat(statusOf(order)).isEqualTo("REFUND_FAILED");
    }

    @Test
    void anAttemptThatDidNotWinCannotBeRefundedHere() throws Exception {
        checkout(4500, "USD").andExpect(status().isCreated());
        String paymentId = jdbc.queryForObject("SELECT payment_id::text FROM payment_transaction WHERE purpose_ref_id = ?",
                String.class, order);
        refund(paymentId, "refund-" + order + "-v1", order, 4500).andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_NOT_REFUNDABLE"));
    }

    private String winner() throws Exception {
        String paymentId = openCheckout();
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        return paymentId;
    }

    private org.springframework.test.web.servlet.ResultActions refund(String paymentId, String operation, UUID orderId,
                                                                      long amount) throws Exception {
        String body = json.writeValueAsString(Map.of("operationId", operation, "orderId", orderId,
                "amount", Map.of("amount", amount, "currency", "USD"), "reasonCode", "BOOKING_REJECTED"));
        return mvc.perform(post("/internal/v1/booking-payments/" + paymentId + "/refunds")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void waitForAdvisoryWaiter() throws InterruptedException {
        for (int i = 0; i < 100; i++) {
            Integer waiting = jdbc.queryForObject(
                    "SELECT count(*) FROM pg_locks WHERE locktype = 'advisory' AND NOT granted", Integer.class);
            if (waiting != null && waiting > 0) {
                return;
            }
            Thread.sleep(50);
        }
        throw new AssertionError("the second checkout never waited for the order lock");
    }

    //M2-35: a Premium purchase uses the same checkout and settlement, with its own purpose. */
    @Test
    void aMembershipCheckoutIsReplayedAndItsWinnerNamesTheMembership(
            @Autowired vn.rmit.roomscanner.cp.payment.service.CheckoutService checkouts) throws Exception {
        var request = new vn.rmit.roomscanner.cp.payment.dto.Payments.CheckoutRequest("MEMBERSHIP", order, customer,
                "membership-" + order, "PAYPAL",
                new vn.rmit.roomscanner.cp.payment.dto.Payments.Money(10_000L, "USD"),
                Instant.parse("2099-01-01T00:00:00Z"));

        var first = checkouts.start(request);
        assertThat(first.paymentStatus()).isEqualTo("PAYER_ACTION_REQUIRED");
        assertThat(checkouts.start(request)).as("a resend opens nothing new").isEqualTo(first);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isEqualTo(1);

        returnFromPayPal(first.cpPaymentId().toString());

        JsonNode event = tree(jdbc.queryForObject("SELECT envelope::text FROM outbox_event WHERE message_key = ?",
                String.class, order.toString()));
        assertThat(event.at("/payload/purpose").asText()).isEqualTo("MEMBERSHIP");
        assertThat(event.at("/payload/purposeRefId").asText()).isEqualTo(order.toString());
        assertThat(event.at("/payload/amount/amount").asLong()).isEqualTo(10_000);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> checkouts.start(request))
                .hasMessage("This membership is already paid.");
    }

    private String orderRef(String paymentId) {
        return jdbc.queryForObject("SELECT psp_order_reference FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId);
    }

    private String statusOf(UUID orderId) {
        return jdbc.queryForObject("SELECT status FROM payment_transaction WHERE purpose_ref_id = ? "
                + "ORDER BY created_at DESC LIMIT 1", String.class, orderId);
    }

    private int outboxEvents() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE message_key = ?", Integer.class,
                order.toString());
    }

    private void returnFromPayPal(String paymentId) throws Exception {
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(paymentId)))
                .andExpect(status().isSeeOther());
    }

    private String key() {
        return "booking-" + order + "-attempt-1";
    }

    private org.springframework.test.web.servlet.ResultActions checkout(long amount, String currency)
            throws Exception {
        return checkout(order, key(), amount, currency, Instant.parse("2099-01-01T00:00:00Z"), "PAYPAL");
    }

    private org.springframework.test.web.servlet.ResultActions checkout(UUID orderId, String key, long amount,
                                                                        String currency, Instant payBy,
                                                                        String provider) throws Exception {
        String body = json.writeValueAsString(Map.of("orderId", orderId, "customerId", customer, "attemptKey", key,
                "purpose", "BOOKING", "paymentProvider", provider,
                "amount", Map.of("amount", amount, "currency", currency), "payBy", payBy.toString()));
        return mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private org.springframework.test.web.servlet.ResultActions webhook(String id, String type, String resource,
                                                                       String signature) throws Exception {
        return mvc.perform(post("/api/v1/payment-callbacks/paypal/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .header("PAYPAL-CERT-URL", "https://api-m.sandbox.paypal.com/v1/notifications/certs/CERT-1")
                .header("PAYPAL-TRANSMISSION-ID", UUID.randomUUID().toString())
                .header("PAYPAL-TRANSMISSION-SIG", signature)
                .header("PAYPAL-TRANSMISSION-TIME", Instant.now().toString())
                .content(event(id, type, resource)));
    }

    private static String event(String id, String type, String resource) {
        return "{\"id\":\"" + id + "\",\"event_version\":\"1.0\",\"event_type\":\"" + type
                + "\",\"resource_type\":\"capture\",\"resource\":" + resource + "}";
    }

    private String captureResource(String paymentId) {
        String ref = orderRef(paymentId);
        return "{\"id\":\"CAP-" + ref + "\",\"status\":\"COMPLETED\",\"supplementary_data\":{\"related_ids\":"
                + "{\"order_id\":\"" + ref + "\"}}}";
    }

    private MockHttpServletRequestBuilder asCustomer(MockHttpServletRequestBuilder request) {
        return request.header("X-User-Id", customer.toString()).header("X-User-Role", "CUSTOMER");
    }

    private JsonNode tree(String body) {
        try {
            return json.readTree(body);
        } catch (Exception unreadable) {
            throw new IllegalStateException(unreadable);
        }
    }
}
