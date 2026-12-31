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
        "cp.payment.operation-listener.enabled=false",
        "cp.payment.frontend-base-url=https://app.example",
        "cp.payment.callback-base-url=https://app.example",
        "cp.payment.expiry-sweep=1h",
        "cp.payment.reconciliation.interval=1h",
        "cp.payment.reconciliation.backoff=300ms",
        "cp.payment.reconciliation.max-backoff=1s",
        "cp.payment.capture-margin=200ms",
        "cp.payment.paypal.client-id=" + PayPalStub.CLIENT_ID,
        "cp.payment.paypal.client-secret=" + PayPalStub.CLIENT_SECRET,
        "cp.payment.paypal.webhook-id=" + PayPalStub.WEBHOOK_ID,
        "cp.payment.paypal.read-timeout=1s",
        "cp.payment.paypal.connect-timeout=1s",
        // The tests ask PayPal for a rate themselves (FxRates.refresh), never in the background.
        "cp.payment.fx.paypal-quotes=false",
        "cp.payment.fx.fixed-rates.VND=25400",
        // The bank rate lapses quickly, so the other tests see the fixed rate again.
        "cp.payment.fx.vietcombank.max-age=1s"})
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
        registry.add("cp.payment.fx.vietcombank.url", () -> PAYPAL.url() + "/vietcombank/pXML.aspx");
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
        final java.util.Map<String, Stored> orders = new java.util.concurrent.ConcurrentHashMap<>();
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
            server.createContext("/internal/v1/booking-orders/", exchange -> {
                String orderId = exchange.getRequestURI().getPath().substring("/internal/v1/booking-orders/".length());
                String query = exchange.getRequestURI().getQuery();
                String customerId = query == null ? "" : query.replace("customerId=", "");
                Stored stored = orders.get(orderId);
                int code = status != 200 ? status
                        : stored == null || !stored.customerId().toString().equals(customerId) ? 404 : 200;
                String body = code == 200 ? stored.body()
                        : "{\"error\":{\"code\":\"" + (code == 404 ? "ORDER_NOT_FOUND" : "UNAVAILABLE") + "\"}}";
                byte[] bytes = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(code, bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
        }

        /** Booking's view of an order for HTTP-30 (InternalOrderController), as Booking sent it before M2-41. */
        void order(UUID orderId, UUID customerId, String status, boolean closed, String holdStatus, long total,
                   Instant expiresAt) {
            orders.put(orderId.toString(), new Stored(customerId, """
                    {"orderId":"%s","quoteId":"q-%s","status":"%s","closed":%s,"holdStatus":"%s",\
                    "expiresAt":"%s","totalAmount":{"amount":%d,"currency":"USD"},"paymentProvider":"PAYPAL"}"""
                    .formatted(orderId, orderId, status, closed, holdStatus, expiresAt, total)));
        }

        /** The same with the M2-41 stay fields that let Payment choose escrow. */
        void order(UUID orderId, UUID customerId, long total, Instant expiresAt, String platformCode,
                   String providerId, java.time.LocalDate checkIn) {
            orders.put(orderId.toString(), new Stored(customerId, """
                    {"orderId":"%s","quoteId":"q-%s","status":"PAYMENT_PENDING","closed":false,"holdStatus":"HELD",\
                    "expiresAt":"%s","totalAmount":{"amount":%d,"currency":"USD"},"paymentProvider":"PAYPAL",\
                    "platformCode":"%s","providerId":"%s","checkIn":"%s"}"""
                    .formatted(orderId, orderId, expiresAt, total, platformCode, providerId, checkIn)));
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
    private vn.rmit.roomscanner.cp.payment.fx.FxRates fxRates;
    @Autowired
    private vn.rmit.roomscanner.cp.payment.service.ReconciliationSweep sweep;
    @Autowired
    private vn.rmit.roomscanner.cp.payment.repository.RefundRepository refundRepository;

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
        BOOKING.put("q-vnd-small", customer, "HELD", 25000, "VND", Instant.now().plusSeconds(600));
        BOOKING.put("q-eur", customer, "HELD", 1000, "EUR", Instant.now().plusSeconds(600));
        BOOKING.put("q-gone", customer, "RELEASED", 1000, "USD", Instant.now().plusSeconds(600));

        // Two live quotes of one customer are priced separately (D23).
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-ten&country=VN")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].provider").value("PAYPAL"))
                .andExpect(jsonPath("$.data.items[0].available").value(true))
                .andExpect(jsonPath("$.data.items[0].supportedCurrencies[0]").value("USD"))
                .andExpect(jsonPath("$.data.items[0].capabilities", hasSize(3)))
                .andExpect(jsonPath("$.data.items[0].capabilities[0]").value("PAY_NOW"))
                .andExpect(jsonPath("$.data.items[0].capabilities[1]").value("REFUND"))
                .andExpect(jsonPath("$.data.items[0].capabilities[2]").value("RETURN_PAYOUT"))
                .andExpect(jsonPath("$.data.unavailableReason").isEmpty());
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-cents&currency=USD")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("AMOUNT_BELOW_MINIMUM"));
        // D28: a VND quote is offered by the USD it would be charged (250,000 VND = US$9.85; 25,000 VND = US$0.99).
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-vnd")))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].provider").value("PAYPAL"))
                .andExpect(jsonPath("$.data.unavailableReason").isEmpty());
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-vnd-small")))
                .andExpect(jsonPath("$.data.items", hasSize(0)))
                .andExpect(jsonPath("$.data.unavailableReason").value("AMOUNT_BELOW_MINIMUM"));
        mvc.perform(asCustomer(get("/api/v1/payments/providers?purpose=BOOKING&quoteId=q-eur")))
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

    // ------------------------------------------------------------------ D28: a VND quote charged in USD

    @Test
    void aVndQuoteIsChargedInUsdAtTheFixedRateAndPaidOutAsUsd() throws Exception {
        // 1,143,000 VND at 25,400 VND per USD = US$45.00, as in the Figma payment frames.
        String paymentId = tree(checkout(1_143_000, "VND").andExpect(status().isCreated()).andReturn()
                .getResponse().getContentAsString()).path("cpPaymentId").asText();
        JsonNode create = tree(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                .findFirst().orElseThrow().body());
        assertThat(create.at("/purchase_units/0/amount/currency_code").asText()).isEqualTo("USD");
        assertThat(create.at("/purchase_units/0/amount/value").asText()).isEqualTo("45.00");
        assertThat(jdbc.queryForMap("""
                SELECT amount_minor, currency, charge_amount_minor, charge_currency, fx_rate::text AS fx_rate,
                       fx_source, fx_quote_id
                FROM payment_transaction WHERE payment_id = ?::uuid""", paymentId))
                .containsEntry("amount_minor", 1_143_000L).containsEntry("currency", "VND")
                .containsEntry("charge_amount_minor", 4500L).containsEntry("charge_currency", "USD")
                .containsEntry("fx_rate", "25400.00000000").containsEntry("fx_source", "FIXED")
                .containsEntry("fx_quote_id", null);
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.baseAmount.amount").value(1_143_000))
                .andExpect(jsonPath("$.data.baseAmount.currency").value("VND"))
                .andExpect(jsonPath("$.data.gatewayAmount.amount").value(4500))
                .andExpect(jsonPath("$.data.gatewayAmount.currency").value("USD"))
                .andExpect(jsonPath("$.data.fxQuote.baseCurrency").value("VND"))
                .andExpect(jsonPath("$.data.fxQuote.gatewayCurrency").value("USD"))
                .andExpect(jsonPath("$.data.fxQuote.rate").value(25400))
                .andExpect(jsonPath("$.data.fxQuote.source").value("FIXED"))
                .andExpect(jsonPath("$.data.fxQuote.fxQuoteId").isEmpty());

        // The capture is checked against the USD PayPal was asked for, not the VND quote.
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        JsonNode event = tree(jdbc.queryForObject("""
                SELECT envelope::text FROM outbox_event WHERE topic = 'rs.cp.payment.events' AND message_key = ?""",
                String.class, order.toString()));
        assertThat(event.at("/payload/amount/amount").asLong()).isEqualTo(1_143_000);
        assertThat(event.at("/payload/amount/currency").asText()).isEqualTo("VND");
        assertThat(event.at("/payload/gatewayAmount/amount").asLong()).isEqualTo(4500);
        assertThat(event.at("/payload/gatewayAmount/currency").asText()).isEqualTo("USD");
        assertThat(event.at("/payload/fxRate").isNumber()).isTrue();
        assertThat(event.at("/payload/fxRate").decimalValue()).isEqualByComparingTo("25400");
        assertThat(event.at("/payload/fxQuoteId").isNull()).isTrue();

        // A refund returns the USD that was captured; the VND quote is not an amount PayPal holds.
        String operation = "refund-" + order + "-v1";
        refund(paymentId, operation, order, 1_143_000).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.error.code").value("REFUND_AMOUNT_MISMATCH"));
        refund(paymentId, operation, order, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"));
        JsonNode refund = tree(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).findFirst()
                .orElseThrow().body());
        assertThat(refund.at("/amount/currency_code").asText()).isEqualTo("USD");
        assertThat(refund.at("/amount/value").asText()).isEqualTo("45.00");
    }

    @Test
    void theUsdChargeIsRoundedUpToTheCent() throws Exception {
        // 1,000,000 / 25,400 = 39.3700… USD: the customer pays US$39.38, never less than the quote.
        checkout(1_000_000, "VND").andExpect(status().isCreated());
        JsonNode create = tree(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                .findFirst().orElseThrow().body());
        assertThat(create.at("/purchase_units/0/amount/value").asText()).isEqualTo("39.38");
    }

    @Test
    void rejectsBlankPayPalRateId() {
        PAYPAL.fxRate = "25000";
        PAYPAL.fxId = " ";
        fxRates.refresh("VND");
        assertThat(fxRates.rate("VND").orElseThrow().source()).isEqualTo("FIXED");
    }

    @Test
    void rejectsMalformedPayPalRateExpiry() {
        PAYPAL.fxRate = "25000";
        PAYPAL.fxExpiry = "invalid-date";
        fxRates.refresh("VND");
        assertThat(fxRates.rate("VND").orElseThrow().source()).isEqualTo("FIXED");
    }

    @Test
    void excessPrecisionFallsBackBeforeChargingAndPersistsTheSameRate() throws Exception {
        PAYPAL.fxRate = "25399.999999999";
        fxRates.refresh("VND");
        String id = tree(checkout(1_143_000, "VND").andExpect(status().isCreated()).andReturn()
                .getResponse().getContentAsString()).path("cpPaymentId").asText();
        mvc.perform(asCustomer(get("/api/v1/payments/" + id)))
                .andExpect(jsonPath("$.data.gatewayAmount.amount").value(4500))
                .andExpect(jsonPath("$.data.fxQuote.rate").value(25400))
                .andExpect(jsonPath("$.data.fxQuote.source").value("FIXED"));
    }

    @Test
    void aPayPalRateCarriesItsFxIdAndStaysLockedForTheAttempt() throws Exception {
        PAYPAL.fxRate = "25000.000000";
        PAYPAL.fxId = "FX-LOCKED";
        fxRates.refresh("VND");
        try {
            mvc.perform(get("/api/v1/payments/exchange-rates?currency=vnd"))
                    .andExpect(jsonPath("$.data.rate").value(25000))
                    .andExpect(jsonPath("$.data.source").value("PAYPAL"));
            JsonNode quote = tree(PAYPAL.calls.stream()
                    .filter(c -> c.path().equals("/v2/pricing/quote-exchange-rates")).findFirst().orElseThrow()
                    .body()).at("/quote_items/0");
            assertThat(quote.path("base_currency").asText()).isEqualTo("USD");
            assertThat(quote.path("quote_currency").asText()).isEqualTo("VND");

            // 2,400,000 VND at 25,000 = US$96.00 (PP contract §4.5 example).
            String paymentId = tree(checkout(2_400_000, "VND").andExpect(status().isCreated()).andReturn()
                    .getResponse().getContentAsString()).path("cpPaymentId").asText();

            // PayPal moves the rate; Booking's retry with the same key keeps the attempt's own rate and order.
            PAYPAL.fxRate = "30000";
            PAYPAL.fxId = "FX-NEW";
            fxRates.refresh("VND");
            checkout(2_400_000, "VND").andExpect(status().isCreated())
                    .andExpect(jsonPath("$.cpPaymentId").value(paymentId));
            assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isEqualTo(1);
            assertThat(tree(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                    .findFirst().orElseThrow().body()).at("/purchase_units/0/amount/value").asText())
                    .isEqualTo("96.00");
            mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                    .andExpect(jsonPath("$.data.gatewayAmount.amount").value(9600))
                    .andExpect(jsonPath("$.data.fxQuote.rate").value(25000))
                    .andExpect(jsonPath("$.data.fxQuote.source").value("PAYPAL"))
                    .andExpect(jsonPath("$.data.fxQuote.fxQuoteId").value("FX-LOCKED"));
        } finally {
            // An expired PayPal rate is never used: back to the fixed rate for the other tests.
            PAYPAL.fxRate = "1";
            PAYPAL.fxExpiry = "2000-01-01T00:00Z";
            fxRates.refresh("VND");
        }
        mvc.perform(get("/api/v1/payments/exchange-rates?currency=VND"))
                .andExpect(jsonPath("$.data.source").value("FIXED"))
                .andExpect(jsonPath("$.data.rate").value(25400));
    }

    @Test
    void withoutAPayPalRateTheVietcombankTransferRateIsLockedAndLapsesToTheFixedRate() throws Exception {
        PAYPAL.vietcombankXml = new String(getClass().getResourceAsStream("/vietcombank-2026-12-29.xml")
                .readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        fxRates.refresh("VND");
        fxRates.refreshVietcombank();
        try {
            mvc.perform(get("/api/v1/payments/exchange-rates?currency=VND"))
                    .andExpect(jsonPath("$.data.rate").value(25770))
                    .andExpect(jsonPath("$.data.source").value("VIETCOMBANK"));
            // 1,143,000 / 25,770 = 44.354… USD → US$44.36
            String paymentId = tree(checkout(1_143_000, "VND").andExpect(status().isCreated()).andReturn()
                    .getResponse().getContentAsString()).path("cpPaymentId").asText();
            assertThat(tree(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders"))
                    .findFirst().orElseThrow().body()).at("/purchase_units/0/amount/value").asText())
                    .isEqualTo("44.36");
            mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                    .andExpect(jsonPath("$.data.fxQuote.rate").value(25770))
                    .andExpect(jsonPath("$.data.fxQuote.source").value("VIETCOMBANK"))
                    .andExpect(jsonPath("$.data.fxQuote.fxQuoteId").isEmpty());
        } finally {
            PAYPAL.vietcombankXml = null;
            Thread.sleep(1_100);
        }
        // The bank stopped answering and its last rate is older than max-age.
        fxRates.refreshVietcombank();
        mvc.perform(get("/api/v1/payments/exchange-rates?currency=VND"))
                .andExpect(jsonPath("$.data.source").value("FIXED"));
    }

    @Test
    void withoutAPayPalContractTheFixedRateIsUsedAndShownAsAnEstimate() throws Exception {
        fxRates.refresh("VND");
        assertThat(PAYPAL.count("POST", "/v2/pricing/quote-exchange-rates")).isEqualTo(1);

        mvc.perform(get("/api/v1/payments/exchange-rates?currency=VND"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=60, public"))
                .andExpect(jsonPath("$.data.baseCurrency").value("USD"))
                .andExpect(jsonPath("$.data.currency").value("VND"))
                .andExpect(jsonPath("$.data.rate").value(25400))
                .andExpect(jsonPath("$.data.source").value("FIXED"))
                .andExpect(jsonPath("$.data.expiresAt").isEmpty());
        mvc.perform(get("/api/v1/payments/exchange-rates?currency=EUR"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("CURRENCY_NOT_SUPPORTED"));
        mvc.perform(get("/api/v1/payments/exchange-rates"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error.fieldErrors[0].field").value("currency"));
        checkout(1_143_000, "VND").andExpect(status().isCreated());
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
        SettlementService workerA = new SettlementService(paymentRepository, refundRepository,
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

    // ------------------------------------------------------------------ M2-41 escrow switched off

    @Test
    void withEscrowSwitchedOffAnEligibleBookingStillPaysNow() throws Exception {
        jdbc.update("""
                INSERT INTO provider_account (platform_code, pp_provider_id, gateway, purpose, status, receiver,
                    receiver_type, masked_reference)
                VALUES ('platform-14', 'p-flag-off', 'PAYPAL', 'RELEASE_PAYEE', 'ACTIVE', 'payee@hotel.example',
                    'EMAIL', '.com') ON CONFLICT DO NOTHING""");
        String body = json.writeValueAsString(Map.of("orderId", order, "customerId", customer, "attemptKey", key(),
                "purpose", "BOOKING", "paymentProvider", "PAYPAL", "amount", Map.of("amount", 4500, "currency", "USD"),
                "payBy", "2099-01-01T00:00:00Z", "platformCode", "platform-14", "providerId", "p-flag-off",
                "checkIn", java.time.LocalDate.now(java.time.ZoneOffset.UTC).plusDays(10).toString()));
        String paymentId = tree(mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON)
                .content(body)).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString())
                .path("cpPaymentId").asText();
        assertThat(jdbc.queryForObject("SELECT capture_mode FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId)).isEqualTo("PAY_NOW");
        assertThat(tree(PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders")).findFirst()
                .orElseThrow().body()).path("intent").asText()).isEqualTo("CAPTURE");
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/")).isZero();
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/authorize")).isZero();
    }

    // ------------------------------------------------------------------ M2-31 HTTP-30, late success, sweep

    @Test
    void aDeclinedAttemptIsRetriedOnTheSameOrderWithANewAttempt() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String first = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(first);
        assertThat(statusOf(order)).isEqualTo("FAILED");

        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        MvcResult started = retry(order, "retry-key-0001").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.orderId").value(order.toString()))
                .andExpect(jsonPath("$.data.quoteId").value("q-" + order))
                .andExpect(jsonPath("$.data.paymentProvider").value("PAYPAL"))
                .andExpect(jsonPath("$.data.orderStatus").value("PAYMENT_PENDING"))
                .andExpect(jsonPath("$.data.paymentStatus").value("PAYER_ACTION_REQUIRED"))
                .andExpect(jsonPath("$.data.checkoutUrl").exists()).andReturn();
        String second = tree(started.getResponse().getContentAsString()).path("data").path("cpPaymentId").asText();
        assertThat(second).isNotEqualTo(first);
        assertThat(orderRef(second)).isNotEqualTo(orderRef(first));

        // The same key replays the same attempt and PayPal order.
        long creates = PAYPAL.count("POST", "/v2/checkout/orders");
        retry(order, "retry-key-0001").andExpect(status().isAccepted())
                .andExpect(jsonPath("$.data.cpPaymentId").value(second));
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders")).isEqualTo(creates);

        returnFromPayPal(second);
        assertThat(jdbc.queryForMap("SELECT status, winner, amount_minor, pay_by FROM payment_transaction "
                + "WHERE payment_id = ?::uuid", second)).containsEntry("status", "SUCCEEDED")
                .containsEntry("winner", true).containsEntry("amount_minor", 4500L);
        assertThat(outboxEvents()).as("one winner event, for the second attempt").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT envelope::text FROM outbox_event WHERE message_key = ?", String.class,
                order.toString())).contains(second);
        retry(order, "retry-key-0002").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
    }

    @Test
    void aRetryIsRefusedWhenTheOrderCannotTakeANewAttempt() throws Exception {
        Instant later = Instant.now().plusSeconds(600);
        mvc.perform(asCustomer(post("/api/v1/bookings/" + order + "/payment-attempts")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        mvc.perform(post("/api/v1/bookings/" + order + "/payment-attempts").header("Idempotency-Key", "key-00000001"))
                .andExpect(status().isUnauthorized());
        retry(order, "key-00000001").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error.code").value("ORDER_NOT_FOUND"));
        BOOKING.order(order, UUID.randomUUID(), "PAYMENT_PENDING", false, "HELD", 4500, later);
        retry(order, "key-00000001").andExpect(status().isNotFound());
        retry(UUID.randomUUID(), "key-00000001").andExpect(status().isNotFound());

        Map<String, String> refusals = new java.util.LinkedHashMap<>();
        refusals.put("closed", "QUOTE_EXPIRED");
        refusals.put("RELEASED", "QUOTE_EXPIRED");
        refusals.put("past", "QUOTE_EXPIRED");
        refusals.put("PAYMENT_VERIFIED", "PAYMENT_ALREADY_SUCCEEDED");
        refusals.put("BOOKING_SUBMISSION_PENDING", "BOOKING_SUBMISSION_STARTED");
        refusals.put("BOOKING_ACCEPTED", "BOOKING_SUBMISSION_STARTED");
        refusals.forEach((state, code) -> {
            BOOKING.order(order, customer, state.startsWith("BOOKING") || state.startsWith("PAYMENT")
                            ? state : "PAYMENT_PENDING", state.equals("closed"), state.equals("RELEASED") ? "RELEASED"
                            : "HELD", 4500, state.equals("past") ? Instant.now().minusSeconds(1) : later);
            try {
                retry(order, "key-" + state).andExpect(status().isConflict())
                        .andExpect(jsonPath("$.error.code").value(code));
            } catch (Exception failure) {
                throw new AssertionError(state, failure);
            }
        });

        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, later);
        openCheckout(); // waiting for the buyer on PayPal
        retry(order, "key-00000002").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ATTEMPT_IN_PROGRESS"));
        BOOKING.status = 503;
        retry(order, "key-00000003").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("BOOKING_TEMPORARILY_UNAVAILABLE"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE purpose_ref_id = ?",
                Integer.class, order)).as("no refused retry created an attempt").isEqualTo(1);
    }

    @Test
    void aKeyUsedForAnotherOrderIsAConflict() throws Exception {
        Instant later = Instant.now().plusSeconds(600);
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, later);
        retry(order, "shared-key-001").andExpect(status().isAccepted());
        UUID other = UUID.randomUUID();
        BOOKING.order(other, customer, "PAYMENT_PENDING", false, "HELD", 4500, later);
        retry(other, "shared-key-001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_CONFLICT"));
    }

    @Test
    void aPendingCaptureIsAskedAboutBeforeANewAttempt() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String first = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(first);
        assertThat(statusOf(order)).isEqualTo("PAYMENT_PENDING");

        retry(order, "pending-key-1").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ATTEMPT_IN_PROGRESS"));
        long queries = PAYPAL.count("GET", "/v2/payments/captures/");
        assertThat(queries).as("PayPal was asked before the refusal").isGreaterThanOrEqualTo(1);

        PAYPAL.settleCapture("CAP-" + orderRef(first), "DECLINED");
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        String second = tree(retry(order, "pending-key-2").andExpect(status().isAccepted()).andReturn().getResponse()
                .getContentAsString()).path("data").path("cpPaymentId").asText();
        assertThat(jdbc.queryForObject("SELECT status FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, first)).as("declined while the customer waited").isEqualTo("FAILED");
        assertThat(second).isNotEqualTo(first);
        assertThat(outboxEvents()).isZero();
    }

    @Test
    void aPendingCaptureThatCompletedMakesTheRetryAPaidOrder() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String first = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(first);
        PAYPAL.settleCapture("CAP-" + orderRef(first), "COMPLETED");

        retry(order, "pending-key-3").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
        assertThat(jdbc.queryForObject("SELECT winner FROM payment_transaction WHERE payment_id = ?::uuid",
                Boolean.class, first)).isTrue();
        assertThat(outboxEvents()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_transaction WHERE purpose_ref_id = ?",
                Integer.class, order)).isEqualTo(1);
    }

    @Test
    void theSweepSettlesAnUnknownCaptureWithoutAReturnOrWebhook() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.ERROR;
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");

        Thread.sleep(400); // quiet for longer than the first backoff
        assertThat(sweep.reconcileAttempts()).as("PayPal still has no answer").isZero();
        assertThat(jdbc.queryForMap("SELECT reconcile_attempts, next_reconcile_at > now() AS later "
                + "FROM payment_transaction WHERE payment_id = ?::uuid", paymentId))
                .containsEntry("reconcile_attempts", 1).containsEntry("later", true);
        long captures = PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture");
        sweep.reconcileAttempts();
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture"))
                .as("not due again yet").isEqualTo(captures);

        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        Thread.sleep(700);
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(statusOf(order)).isEqualTo("SUCCEEDED");
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture")).map(PayPalStub.Call::requestId)
                .distinct()).as("the same capture request every time").containsExactly("cp-" + paymentId + "-capture");
        assertThat(outboxEvents()).isEqualTo(1);
    }

    @Test
    void theSweepVerifiesACaptureThatLandedAfterTheHoldEnded() throws Exception {
        String paymentId = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.SLOW_COMPLETED; // PayPal captured, CP's read timed out
        returnFromPayPal(paymentId);
        assertThat(statusOf(order)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        jdbc.update("UPDATE payment_transaction SET pay_by = now() - interval '1 second', "
                + "updated_at = now() - interval '1 second' WHERE payment_id = ?::uuid", paymentId);
        long captures = PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture");

        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/capture"))
                .as("after the hold only the order is read").isEqualTo(captures);
        assertThat(jdbc.queryForObject("SELECT winner FROM payment_transaction WHERE payment_id = ?::uuid",
                Boolean.class, paymentId)).as("Booking gets it and PP decides (D20)").isTrue();
        assertThat(outboxEvents()).isEqualTo(1);
    }

    /**
     * The one-open-attempt rule keeps a second charge from happening; this forces the state anyway (an attempt
     * left unknown next to a winner) to check the sweep's defence of contract §8.4 rules 2 and 4. The closed-attempt
     * path the webhook takes is covered without any status edit by
     * {@link #aCaptureCompletedOnADeclinedAttemptIsRefundedOnceAfterAnotherAttemptWon}.
     */
    @Test
    void aLateExtraSuccessIsRefundedOnceAndNeverReachesBooking() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String late = openCheckout();
        jdbc.update("UPDATE payment_transaction SET status = 'FAILED' WHERE payment_id = ?::uuid", late);
        String winner = tree(retry(order, "late-key-0001").andExpect(status().isAccepted()).andReturn().getResponse()
                .getContentAsString()).path("data").path("cpPaymentId").asText();
        returnFromPayPal(winner);
        assertThat(outboxEvents()).isEqualTo(1);
        jdbc.update("UPDATE payment_transaction SET status = 'UNKNOWN_REQUIRES_RECONCILIATION', "
                + "capture_requested_at = now(), updated_at = now() - interval '1 second' WHERE payment_id = ?::uuid",
                late);

        PAYPAL.refund = "ERROR";
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT status, winner, failure_code FROM payment_transaction "
                + "WHERE payment_id = ?::uuid", late)).containsEntry("status", "REFUND_PENDING")
                .containsEntry("winner", false).containsEntry("failure_code", "LATE_SUCCESS_REQUIRES_COMPENSATION");
        assertThat(outboxEvents()).as("never handed to Booking, so no second PP-04").isEqualTo(1);

        assertThat(sweep.compensateLateSuccesses()).as("PayPal did not answer").isZero();
        assertThat(sweep.compensateLateSuccesses()).as("waits its backoff").isZero();
        PAYPAL.refund = "COMPLETED";
        Thread.sleep(700);
        assertThat(sweep.compensateLateSuccesses()).isEqualTo(1);
        assertThat(sweep.compensateLateSuccesses()).isZero();

        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId)
                .toList()).containsExactly("cp-late-" + late + "-v1", "cp-late-" + late + "-v1");
        assertThat(jdbc.queryForMap("SELECT operation_id, status, reason_code, amount_minor FROM payment_refund "
                + "WHERE payment_id = ?::uuid", late)).containsEntry("operation_id", "late-" + late + "-v1")
                .containsEntry("status", "SUCCEEDED").containsEntry("reason_code", "LATE_SUCCESS_REQUIRES_COMPENSATION")
                .containsEntry("amount_minor", 4500L);
        mvc.perform(asCustomer(get("/api/v1/payments/" + late))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REFUNDED"))
                .andExpect(jsonPath("$.data.failureCode").value("LATE_SUCCESS_REQUIRES_COMPENSATION"));
        assertThat(jdbc.queryForMap("SELECT status, winner FROM payment_transaction WHERE payment_id = ?::uuid",
                winner)).containsEntry("status", "SUCCEEDED").containsEntry("winner", true);
    }

    /**
     * PR #135 P1 (contract §8.4 rule 2, D5b) without any status edit: attempt A is declined, HTTP-30 opens B and B
     * wins, then PayPal shows a completed capture for A after all. The signed webhook for A is verified with PayPal,
     * A is recorded as the extra charge and refunded once, however often and under whichever event ID PayPal
     * delivers it.
     */
    @Test
    void aCaptureCompletedOnADeclinedAttemptIsRefundedOnceAfterAnotherAttemptWon() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String declined = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(declined);
        assertThat(paymentRow(declined)).containsEntry("status", "FAILED");
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        String winner = tree(retry(order, "extra-key-0001").andExpect(status().isAccepted()).andReturn().getResponse()
                .getContentAsString()).path("data").path("cpPaymentId").asText();
        returnFromPayPal(winner);
        assertThat(paymentRow(winner)).containsEntry("status", "SUCCEEDED").containsEntry("winner", true);
        assertThat(outboxEvents()).isEqualTo(1);

        String capture = PAYPAL.completeCapture(orderRef(declined));
        String eventId = "WH-EVT-" + UUID.randomUUID();

        // PayPal cannot show the capture: nothing is decided and PayPal must deliver the event again.
        PAYPAL.captureReadsFail = true;
        webhook(eventId, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_PROVIDER_UNAVAILABLE"));
        assertThat(processed(eventId)).isFalse();
        assertThat(paymentRow(declined)).containsEntry("status", "FAILED");
        assertThat(refundsOf(declined)).isZero();

        PAYPAL.captureReadsFail = false;
        webhook(eventId, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(processed(eventId)).isTrue();
        // The same delivery again, and the same capture under another event ID.
        webhook(eventId, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        String otherEvent = "WH-EVT-" + UUID.randomUUID();
        webhook(otherEvent, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(processed(otherEvent)).isTrue();

        assertThat(paymentRow(declined)).containsEntry("status", "REFUND_PENDING").containsEntry("winner", false)
                .containsEntry("psp_capture_reference", capture).containsEntry("gateway_amount_minor", 4500L)
                .containsEntry("failure_code", "LATE_SUCCESS_REQUIRES_COMPENSATION");
        assertThat(refundsOf(declined)).as("exactly one refund for the extra charge").isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT operation_id, status, reason_code, amount_minor, currency FROM payment_refund "
                + "WHERE payment_id = ?::uuid", declined)).containsEntry("operation_id", "late-" + declined + "-v1")
                .containsEntry("status", "PENDING").containsEntry("reason_code", "LATE_SUCCESS_REQUIRES_COMPENSATION")
                .containsEntry("amount_minor", 4500L).containsEntry("currency", "USD");
        assertThat(outboxEvents()).as("one Booking event, for the winner only").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT envelope::text FROM outbox_event WHERE message_key = ?", String.class,
                order.toString())).contains(winner).doesNotContain(declined);

        assertThat(sweep.compensateLateSuccesses()).isEqualTo(1);
        assertThat(sweep.compensateLateSuccesses()).isZero();
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId)
                .toList()).containsExactly("cp-late-" + declined + "-v1");
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/" + capture + "/refund")).isEqualTo(1);
        mvc.perform(asCustomer(get("/api/v1/payments/" + declined))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REFUNDED"))
                .andExpect(jsonPath("$.data.failureCode").value("LATE_SUCCESS_REQUIRES_COMPENSATION"));
        assertThat(paymentRow(winner)).containsEntry("status", "SUCCEEDED").containsEntry("winner", true);

        // A delivery after the refund still changes nothing.
        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.COMPLETED", captureResource(declined),
                PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());
        assertThat(refundsOf(declined)).isEqualTo(1);
        assertThat(paymentRow(declined)).containsEntry("status", "REFUNDED");
        assertThat(outboxEvents()).isEqualTo(1);
    }

    /**
     * §8.4 rules 1 and 3: with no winner yet, a charge PayPal confirms for a declined attempt wins like any verified
     * success. Booking sends the one PP-04 and PP decides; Payment refunds nothing on its own.
     */
    @Test
    void aCaptureCompletedOnAClosedAttemptWinsWhenNoAttemptHasWon() throws Exception {
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String declined = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(declined);
        assertThat(paymentRow(declined)).containsEntry("status", "FAILED");
        String capture = PAYPAL.completeCapture(orderRef(declined));

        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.COMPLETED", captureResource(declined),
                PayPalStub.VALID_SIGNATURE).andExpect(status().isOk());
        assertThat(paymentRow(declined)).containsEntry("status", "SUCCEEDED").containsEntry("winner", true)
                .containsEntry("psp_capture_reference", capture).containsEntry("failure_code", null);
        assertThat(refundsOf(declined)).isZero();
        assertThat(outboxEvents()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT envelope::text FROM outbox_event WHERE message_key = ?", String.class,
                order.toString())).contains(declined).contains(capture);
        retry(order, "after-late-0001").andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
    }

    /** Only PayPal's own record counts: another order's capture, another amount or a declined capture is not a charge. */
    @Test
    void aClosedAttemptIsReopenedOnlyByAMatchingCompletedCapture() throws Exception {
        String declined = openCheckout();
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(declined);
        String ref = orderRef(declined);

        // The event names a capture that PayPal shows under another order.
        PAYPAL.putCapture("CAP-FOREIGN-" + ref, "ORDER-FOREIGN", "COMPLETED", "45.00");
        String foreign = "WH-EVT-" + UUID.randomUUID();
        webhook(foreign, "PAYMENT.CAPTURE.COMPLETED", "{\"id\":\"CAP-FOREIGN-" + ref
                + "\",\"status\":\"COMPLETED\",\"supplementary_data\":{\"related_ids\":{\"order_id\":\"" + ref
                + "\"}}}", PayPalStub.VALID_SIGNATURE).andExpect(status().isServiceUnavailable());
        assertThat(processed(foreign)).isFalse();

        // PayPal shows another amount: left for a person, never recorded or refunded automatically.
        PAYPAL.putCapture("CAP-" + ref, ref, "COMPLETED", "1.00");
        String mismatch = "WH-EVT-" + UUID.randomUUID();
        webhook(mismatch, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isServiceUnavailable());
        assertThat(processed(mismatch)).isFalse();

        // The body says COMPLETED, PayPal says DECLINED: no charge, the event is done.
        PAYPAL.putCapture("CAP-" + ref, ref, "DECLINED", "45.00");
        String noCharge = "WH-EVT-" + UUID.randomUUID();
        webhook(noCharge, "PAYMENT.CAPTURE.COMPLETED", captureResource(declined), PayPalStub.VALID_SIGNATURE)
                .andExpect(status().isOk());
        assertThat(processed(noCharge)).isTrue();

        assertThat(paymentRow(declined)).containsEntry("status", "FAILED").containsEntry("winner", false)
                .containsEntry("failure_code", "INSTRUMENT_DECLINED");
        assertThat(refundsOf(declined)).isZero();
        assertThat(outboxEvents()).isZero();
    }

    private Map<String, Object> paymentRow(String paymentId) {
        return jdbc.queryForMap("SELECT status, winner, psp_capture_reference, gateway_amount_minor, failure_code "
                + "FROM payment_transaction WHERE payment_id = ?::uuid", paymentId);
    }

    private int refundsOf(String paymentId) {
        return jdbc.queryForObject("SELECT count(*) FROM payment_refund WHERE payment_id = ?::uuid", Integer.class,
                paymentId);
    }

    private boolean processed(String eventId) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
                "SELECT processed_at IS NOT NULL FROM payment_gateway_event WHERE event_id = ?", Boolean.class, eventId));
    }

    private org.springframework.test.web.servlet.ResultActions retry(UUID orderId, String key) throws Exception {
        return mvc.perform(asCustomer(post("/api/v1/bookings/" + orderId + "/payment-attempts"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentProvider\":\"PAYPAL\"}"));
    }

    // ------------------------------------------------------------------ M2-30 refund after PP rejection

    @Test
    void aSharedPmsCancellationRefundsTheWinnerOnce() throws Exception {
        String paymentId = winner();
        String body = json.writeValueAsString(Map.of("operationId", "pms-" + paymentId, "orderId", order,
                "amount", Map.of("amount", 4500, "currency", "USD"), "reasonCode", "PMS_CANCELLATION"));
        PAYPAL.refund = "COMPLETED";
        for (int attempt = 0; attempt < 2; attempt++) {
            mvc.perform(post("/internal/v1/booking-payments/" + paymentId + "/refunds")
                    .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUCCEEDED"));
        }
        assertThat(PAYPAL.count("POST", "/v2/payments/captures/")).isOne();
        assertThat(statusOf(order)).isEqualTo("REFUNDED");
    }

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

    //M2-35: a Premium purchase uses the same checkout and settlement, with its own purpose.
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
