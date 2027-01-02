package vn.rmit.roomscanner.cp.payment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HashMap;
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
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.MountableFile;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.psp.PayPalAdapter;
import vn.rmit.roomscanner.cp.payment.service.ReconciliationSweep;
import vn.rmit.roomscanner.cp.payment.service.SettlementService;

/**
 * M2-41 escrow capture end to end inside Payment (ESCROW.md rules 1, 5 and 6; contract §1.4, §8.5 R7): escrow is
 * switched on with the AUTHORIZE and CAPTURE capabilities, provider {@code p-1} of {@code platform-14} has an ACTIVE
 * {@code RELEASE_PAYEE}, and the local PayPal stub plays Orders v2 authorize and Payments v2 authorizations.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(properties = {
        "eureka.client.enabled=false",
        "cp.payment.fx.vietcombank.enabled=false",
        "cp.payment.fx.paypal-quotes=false",
        "cp.payment.fx.fixed-rates.VND=25400",
        "cp.messaging.outbox.relay-enabled=false",
        "cp.payment.operation-listener.enabled=false",
        "cp.payment.frontend-base-url=https://app.example",
        "cp.payment.callback-base-url=https://app.example",
        "cp.payment.expiry-sweep=1h",
        "cp.payment.reconciliation.interval=1h",
        "cp.payment.reconciliation.backoff=300ms",
        "cp.payment.reconciliation.max-backoff=1s",
        "cp.payment.capture-margin=200ms",
        "cp.payment.escrow.enabled=true",
        "cp.payment.providers.paypal.capabilities=PAY_NOW,REFUND,RETURN_PAYOUT,AUTHORIZE,CAPTURE",
        "cp.payment.paypal.client-id=" + PayPalStub.CLIENT_ID,
        "cp.payment.paypal.client-secret=" + PayPalStub.CLIENT_SECRET,
        "cp.payment.paypal.webhook-id=" + PayPalStub.WEBHOOK_ID,
        "cp.payment.paypal.read-timeout=1s",
        "cp.payment.paypal.connect-timeout=1s"})
class EscrowFlowTests {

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
    static final PaymentFlowTests.BookingStub BOOKING = new PaymentFlowTests.BookingStub();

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

    @AfterAll
    static void stopStubs() {
        PAYPAL.stop();
        BOOKING.server.stop(0);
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
    private ReconciliationSweep sweep;
    @Autowired
    private PayPalAdapter payPalAdapter;

    private UUID customer;
    private UUID order;

    @BeforeEach
    void fresh() {
        PAYPAL.reset();
        BOOKING.status = 200;
        customer = UUID.randomUUID();
        order = UUID.randomUUID();
        payee("p-1", "ACTIVE");
    }

    // ------------------------------------------------------------------ mode selection

    @Test
    void escrowIsChosenOnlyWhenEveryConditionHolds() throws Exception {
        LocalDate soon = today().plusDays(10);
        assertThat(modeOf(checkout(order, "p-1", soon))).isEqualTo("ESCROW");
        assertThat(intentOf(order)).isEqualTo("AUTHORIZE");

        assertThat(modeOf(checkout(UUID.randomUUID(), "p-1", today().plusDays(150))))
                .as("check-in exactly 150 days away").isEqualTo("ESCROW");
        assertThat(modeOf(checkout(UUID.randomUUID(), "p-1", today().plusDays(151))))
                .as("check-in 151 days away").isEqualTo("PAY_NOW");
        assertThat(modeOf(checkout(UUID.randomUUID(), "p-unregistered", soon)))
                .as("no RELEASE_PAYEE").isEqualTo("PAY_NOW");
        payee("p-disabled", "DISABLED");
        assertThat(modeOf(checkout(UUID.randomUUID(), "p-disabled", soon)))
                .as("a DISABLED RELEASE_PAYEE").isEqualTo("PAY_NOW");
        UUID older = UUID.randomUUID();
        assertThat(modeOf(checkout(older, null, null))).as("Booking without the stay fields").isEqualTo("PAY_NOW");
        assertThat(intentOf(older)).isEqualTo("CAPTURE");

        // HTTP-30 as an order's first attempt uses the same rule, with the stay from Booking's order read.
        UUID viaRetry = UUID.randomUUID();
        BOOKING.order(viaRetry, customer, 4500, Instant.now().plusSeconds(600), "platform-14", "p-1", soon);
        retry(viaRetry, "first-escrow-key").andExpect(status().isAccepted());
        assertThat(jdbc.queryForObject("SELECT capture_mode FROM payment_transaction WHERE purpose_ref_id = ?",
                String.class, viaRetry)).isEqualTo("ESCROW");
    }

    // ------------------------------------------------------------------ authorize, capture, held

    @Test
    void anApprovedEscrowOrderIsAuthorizedThenCapturedAndHeldForBooking() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        returnFromPayPal(paymentId);
        String ref = orderRef(paymentId);

        assertThat(PAYPAL.calls.stream().filter(c -> c.method().equals("POST") && !c.path().equals("/v1/oauth2/token")
                && !c.path().equals("/v2/checkout/orders")).map(c -> c.path() + " " + c.requestId()))
                .containsExactly("/v2/checkout/orders/" + ref + "/authorize cp-" + paymentId + "-authorize",
                        "/v2/payments/authorizations/AUTH-" + ref + "/capture cp-" + paymentId + "-capture");
        JsonNode captureBody = tree(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture")).findFirst()
                .orElseThrow().body());
        assertThat(captureBody.path("final_capture").asBoolean()).isTrue();
        assertThat(captureBody.at("/amount/value").asText()).isEqualTo("45.00");
        assertThat(captureBody.at("/amount/currency_code").asText()).isEqualTo("USD");

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId);
        assertThat(row).containsEntry("status", "CAPTURED_HELD").containsEntry("winner", true)
                .containsEntry("capture_mode", "ESCROW")
                .containsEntry("psp_authorization_reference", "AUTH-" + ref)
                .containsEntry("psp_capture_reference", "CAP-" + ref)
                .containsEntry("gateway_amount_minor", 4500L)
                .containsEntry("payer_reference", PayPalStub.payerOf(ref));
        assertThat(row.get("authorized_at")).isNotNull();

        JsonNode event = singleEvent();
        assertThat(event.path("type").asText()).isEqualTo("payment.attempt.succeeded");
        assertThat(event.at("/payload/paymentStatus").asText()).isEqualTo("CAPTURED_HELD");
        assertThat(event.at("/payload/captureReference").asText()).isEqualTo("CAP-" + ref);
        assertThat(event.at("/payload/amount/amount").asLong()).isEqualTo(4500);

        // HTTP-29 shows the §1.4 status ("Paid, held until the provider confirms", ESCROW.md rule 5).
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId))).andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CAPTURED_HELD"))
                .andExpect(jsonPath("$.data.authorizedAt").isNotEmpty())
                .andExpect(jsonPath("$.data.capturedAt").value("2026-12-19T05:00:00Z"))
                .andExpect(jsonPath("$.data.checkoutUrl").isEmpty())
                .andExpect(jsonPath("$.data.failureCode").doesNotExist());

        // A reload or a CHECKOUT.ORDER.APPROVED webhook settles nothing again.
        returnFromPayPal(paymentId);
        webhook("WH-EVT-" + UUID.randomUUID(), "CHECKOUT.ORDER.APPROVED", "{\"id\":\"" + ref + "\"}")
                .andExpect(status().isOk());
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + ref + "/authorize")).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/")).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + ref + "/capture")).as("never a pay-now capture")
                .isZero();
        assertThat(events()).isEqualTo(1);
        checkoutRequest(order, "booking-" + order + "-attempt-2", "p-1", today().plusDays(10))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_SUCCEEDED"));
    }

    @Test
    void theApprovalWebhookAuthorizesAndCapturesWithoutAReturn() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        webhook("WH-EVT-" + UUID.randomUUID(), "CHECKOUT.ORDER.APPROVED",
                "{\"id\":\"" + orderRef(paymentId) + "\",\"status\":\"APPROVED\"}").andExpect(status().isOk());
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
        assertThat(events()).isEqualTo(1);
    }

    @Test
    void theHoldEndingAfterAuthorizationVoidsItWithoutACapture() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        String ref = orderRef(paymentId);
        PAYPAL.authorize = PayPalStub.Authorize.SLOW; // PayPal authorized, CP's read timed out
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/")).isZero();

        expireHold(paymentId);
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);

        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + ref + "/authorize"))
                .as("never a new authorize after the hold").isEqualTo(1);
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/void")).map(PayPalStub.Call::requestId))
                .containsExactly("cp-" + paymentId + "-void");
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + ref + "/capture")).isZero();
        assertThat(PAYPAL.authorizations.get("AUTH-" + ref).path("status").asText()).isEqualTo("VOIDED");
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("EXPIRED"))
                .andExpect(jsonPath("$.data.failureCode").value("HOLD_ENDED_AUTHORIZATION_VOIDED"));
        assertThat(events()).as("no PP-04").isZero();
    }

    @Test
    void anAuthorizedAttemptIsNotExpiredByTheClockButVoidedByTheSweep() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        String ref = orderRef(paymentId);
        // PayPal holds an authorization CP recorded, and the worker crashed before it sent the capture.
        payPalAdapter.authorize(ref, "cp-" + paymentId + "-authorize", Instant.now().plusSeconds(60));
        jdbc.update("""
                UPDATE payment_transaction SET psp_authorization_reference = ?, authorized_at = now(),
                    authorize_requested_at = now(), pay_by = now() - interval '1 second',
                    updated_at = now() - interval '1 second'
                WHERE payment_id = ?::uuid""", "AUTH-" + ref, paymentId);

        settlement.expireUnapproved();
        assertThat(statusOf(paymentId)).as("the expiry sweep never closes an authorization")
                .isEqualTo("PAYER_ACTION_REQUIRED");

        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + ref + "/void")).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + ref + "/capture")).isZero();
        assertThat(jdbc.queryForMap("SELECT status, failure_code FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId)).containsEntry("status", "EXPIRED")
                .containsEntry("failure_code", "HOLD_ENDED_AUTHORIZATION_VOIDED");
        assertThat(events()).isZero();
    }

    @Test
    void anApprovalAfterTheHoldNeitherAuthorizesNorCaptures() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        expireHold(paymentId);
        returnFromPayPal(paymentId);
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/authorize")).isZero();
        assertThat(jdbc.queryForMap("SELECT status, failure_code FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId)).containsEntry("status", "EXPIRED").containsEntry("failure_code", "CHECKOUT_EXPIRED");
    }

    // ------------------------------------------------------------------ capture outcomes

    @Test
    void aPendingCaptureIsNeverPaidUntilAVerifiedWebhookConfirmsIt() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("PAYMENT_PENDING");
        assertThat(events()).isZero();
        mvc.perform(asCustomer(get("/api/v1/payments/" + paymentId)))
                .andExpect(jsonPath("$.data.status").value("PAYMENT_PENDING"));

        PAYPAL.settleCapture("CAP-" + orderRef(paymentId), "COMPLETED");
        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.COMPLETED", captureResource(paymentId))
                .andExpect(status().isOk());
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
        assertThat(singleEvent().at("/payload/paymentStatus").asText()).isEqualTo("CAPTURED_HELD");
    }

    @Test
    void aPendingCaptureIsSettledByTheSweep() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(paymentId);
        PAYPAL.settleCapture("CAP-" + orderRef(paymentId), "COMPLETED");
        Thread.sleep(400);
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/")).as("read, not captured again")
                .isEqualTo(1);
        assertThat(events()).isEqualTo(1);
    }

    /** Review of #139, P0: a slow authorization read must not undo the capture another worker recorded. */
    @Test
    void aDelayedAuthorizationReadNeverTurnsTheHeldWinnerIntoARefund() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.authorize = PayPalStub.Authorize.PENDING;
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        PAYPAL.settleAuthorization("AUTH-" + orderRef(paymentId), "CREATED");

        // Worker A plans QUERY_AUTH and its PayPal read is slow; worker B reads, authorizes and captures meanwhile.
        PAYPAL.authorizationReadDelayMillis = 600;
        java.util.concurrent.CompletableFuture<SettlementService.Outcome> workerA =
                java.util.concurrent.CompletableFuture.supplyAsync(() -> settlement.settle(UUID.fromString(paymentId)));
        assertThat(PAYPAL.authorizationReadStarted.await(5, java.util.concurrent.TimeUnit.SECONDS)).isTrue();
        settlement.settle(UUID.fromString(paymentId));
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
        assertThat(PAYPAL.authorizations.get("AUTH-" + orderRef(paymentId)).path("status").asText())
                .isEqualTo("CAPTURED");

        workerA.get(10, java.util.concurrent.TimeUnit.SECONDS); // A now applies its CAPTURED answer late
        assertThat(jdbc.queryForMap("SELECT status, winner, failure_code FROM payment_transaction "
                + "WHERE payment_id = ?::uuid", paymentId)).containsEntry("status", "CAPTURED_HELD")
                .containsEntry("winner", true).containsEntry("failure_code", null);
        assertThat(events()).as("one held winner, one Booking event").isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payment_refund WHERE payment_id = ?::uuid",
                Integer.class, paymentId)).isZero();

        settlement.settle(UUID.fromString(paymentId)); // and again: nothing changes
        assertThat(events()).isEqualTo(1);
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
    }

    /** Review of #139, P2: a capture later found declined also releases the buyer's authorization, once. */
    @Test
    void aPendingCaptureLaterDeclinedReleasesTheAuthorizationOnce() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.PENDING;
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("PAYMENT_PENDING");
        String authorization = "AUTH-" + orderRef(paymentId);
        PAYPAL.settleAuthorization(authorization, "CREATED"); // PayPal still holds the authorization open
        PAYPAL.settleCapture("CAP-" + orderRef(paymentId), "DECLINED");

        Thread.sleep(400);
        sweep.reconcileAttempts();
        assertThat(statusOf(paymentId)).isEqualTo("FAILED");
        assertThat(PAYPAL.authorizations.get(authorization).path("status").asText()).isEqualTo("VOIDED");
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/" + authorization + "/void")).isEqualTo(1);
        assertThat(events()).as("a declined capture never reaches Booking").isZero();

        Thread.sleep(400);
        sweep.reconcileAttempts();
        webhook("WH-EVT-" + UUID.randomUUID(), "PAYMENT.CAPTURE.DECLINED", captureResource(paymentId))
                .andExpect(status().isOk());
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/" + authorization + "/void"))
                .as("no second void").isEqualTo(1);
    }

    @Test
    void aDeclinedCaptureFailsAndTheRetryOfTheOrderStaysEscrow() throws Exception {
        String first = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(first);
        mvc.perform(asCustomer(get("/api/v1/payments/" + first)))
                .andExpect(jsonPath("$.data.status").value("FAILED"))
                .andExpect(jsonPath("$.data.failureCode").value("INSTRUMENT_DECLINED"));
        assertThat(events()).as("a failed capture never reaches Booking").isZero();
        assertThat(PAYPAL.authorizations.get("AUTH-" + orderRef(first)).path("status").asText())
                .as("the authorization is released for the buyer").isEqualTo("VOIDED");

        // HTTP-30 keeps the order's mode, even though Booking's order read has no stay fields.
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String second = tree(retry(order, "escrow-retry-01").andExpect(status().isAccepted()).andReturn()
                .getResponse().getContentAsString()).at("/data/cpPaymentId").asText();
        assertThat(jdbc.queryForObject("SELECT capture_mode FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, second)).isEqualTo("ESCROW");
        assertThat(intentOf(second, true)).isEqualTo("AUTHORIZE");
        returnFromPayPal(second);
        assertThat(statusOf(second)).isEqualTo("CAPTURED_HELD");
        assertThat(singleEvent().at("/payload/paymentId").asText()).isEqualTo(second);
    }

    @Test
    void aPayNowOrderStaysPayNowOnItsRetry() throws Exception {
        String first = checkout(order, null, null);
        PAYPAL.capture = PayPalStub.Capture.INSTRUMENT_DECLINED;
        returnFromPayPal(first);
        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        BOOKING.order(order, customer, 4500, Instant.now().plusSeconds(600), "platform-14", "p-1",
                today().plusDays(10));
        String second = tree(retry(order, "paynow-retry-01").andExpect(status().isAccepted()).andReturn()
                .getResponse().getContentAsString()).at("/data/cpPaymentId").asText();
        assertThat(jdbc.queryForObject("SELECT capture_mode FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, second)).isEqualTo("PAY_NOW");
        returnFromPayPal(second);
        assertThat(statusOf(second)).isEqualTo("SUCCEEDED");
        assertThat(singleEvent().at("/payload/paymentStatus").asText()).isEqualTo("SUCCEEDED");
    }

    @Test
    void aCaptureTimeoutIsUnknownAndTheSweepRepeatsTheSameCaptureRequest() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.SLOW_COMPLETED;
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        assertThat(events()).isZero();

        PAYPAL.capture = PayPalStub.Capture.COMPLETED;
        Thread.sleep(400);
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/capture")).map(PayPalStub.Call::requestId)
                .distinct()).as("the same capture request every time").containsExactly("cp-" + paymentId + "-capture");
        assertThat(PAYPAL.count("POST", "/v2/checkout/orders/" + orderRef(paymentId) + "/authorize")).isEqualTo(1);
        assertThat(events()).isEqualTo(1);
    }

    @Test
    void aCaptureThatLandedBeforeTheHoldEndedIsVerifiedAfterItInsteadOfVoided() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.capture = PayPalStub.Capture.SLOW_COMPLETED;
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("UNKNOWN_REQUIRES_RECONCILIATION");
        expireHold(paymentId);
        long captures = PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + orderRef(paymentId) + "/capture");

        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + orderRef(paymentId) + "/capture"))
                .as("no capture POST after the hold").isEqualTo(captures);
        assertThat(PAYPAL.count("POST", "/v2/payments/authorizations/AUTH-" + orderRef(paymentId) + "/void"))
                .as("PayPal refused the void: captured already").isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT status, winner FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId)).containsEntry("status", "CAPTURED_HELD").containsEntry("winner", true);
        assertThat(events()).as("Booking gets it and PP decides (D20)").isEqualTo(1);
    }

    @Test
    void aVoidWithoutAnAnswerIsAskedAgainByTheSweep() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        PAYPAL.authorize = PayPalStub.Authorize.SLOW;
        returnFromPayPal(paymentId);
        expireHold(paymentId);
        PAYPAL.voidBehaviour = "ERROR";
        assertThat(sweep.reconcileAttempts()).isZero();
        assertThat(jdbc.queryForMap("SELECT status, failure_code FROM payment_transaction WHERE payment_id = ?::uuid",
                paymentId)).containsEntry("status", "UNKNOWN_REQUIRES_RECONCILIATION")
                .containsEntry("failure_code", "HOLD_ENDED_BEFORE_CAPTURE");

        PAYPAL.voidBehaviour = "OK";
        Thread.sleep(700);
        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/void")).map(PayPalStub.Call::requestId)
                .distinct()).containsExactly("cp-" + paymentId + "-void");
        assertThat(statusOf(paymentId)).isEqualTo("EXPIRED");
    }

    // ------------------------------------------------------------------ refunds of held funds

    @Test
    void aRejectedEscrowBookingIsRefundedFromTheHeldCapture() throws Exception {
        String paymentId = checkout(order, "p-1", today().plusDays(10));
        returnFromPayPal(paymentId);
        assertThat(statusOf(paymentId)).isEqualTo("CAPTURED_HELD");

        String operation = "refund-" + order + "-v1";
        refund(paymentId, operation, 4500).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCEEDED"))
                .andExpect(jsonPath("$.refundReference").value("REF-CAP-" + orderRef(paymentId)));
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(c -> c.path() + " "
                + c.requestId())).containsExactly("/v2/payments/captures/CAP-" + orderRef(paymentId) + "/refund cp-"
                + operation);
        assertThat(statusOf(paymentId)).isEqualTo("REFUNDED");
    }

    @Test
    void aLateExtraEscrowCaptureIsRefundedOnceAndNeverReachesBooking() throws Exception {
        String late = checkout(order, "p-1", today().plusDays(10));
        jdbc.update("UPDATE payment_transaction SET status = 'FAILED' WHERE payment_id = ?::uuid", late);
        BOOKING.order(order, customer, "PAYMENT_PENDING", false, "HELD", 4500, Instant.now().plusSeconds(600));
        String winner = tree(retry(order, "late-escrow-01").andExpect(status().isAccepted()).andReturn()
                .getResponse().getContentAsString()).at("/data/cpPaymentId").asText();
        returnFromPayPal(winner);
        assertThat(statusOf(winner)).isEqualTo("CAPTURED_HELD");

        // The first attempt's authorization is captured after all (the case the one-open rule normally prevents).
        String ref = orderRef(late);
        payPalAdapter.authorize(ref, "cp-" + late + "-authorize", Instant.now().plusSeconds(60));
        jdbc.update("""
                UPDATE payment_transaction SET status = 'UNKNOWN_REQUIRES_RECONCILIATION', authorize_requested_at = now(),
                    psp_authorization_reference = ?, authorized_at = now(), capture_requested_at = now(),
                    updated_at = now() - interval '1 second'
                WHERE payment_id = ?::uuid""", "AUTH-" + ref, late);

        assertThat(sweep.reconcileAttempts()).isEqualTo(1);
        assertThat(jdbc.queryForMap("SELECT status, winner, failure_code FROM payment_transaction "
                + "WHERE payment_id = ?::uuid", late)).containsEntry("status", "REFUND_PENDING")
                .containsEntry("winner", false).containsEntry("failure_code", "LATE_SUCCESS_REQUIRES_COMPENSATION");
        assertThat(events()).as("only the winner reaches Booking").isEqualTo(1);
        assertThat(sweep.compensateLateSuccesses()).isEqualTo(1);
        assertThat(PAYPAL.calls.stream().filter(c -> c.path().endsWith("/refund")).map(PayPalStub.Call::requestId))
                .containsExactly("cp-late-" + late + "-v1");
        assertThat(statusOf(late)).isEqualTo("REFUNDED");
        assertThat(statusOf(winner)).isEqualTo("CAPTURED_HELD");
    }

    // ------------------------------------------------------------------ helpers

    private static LocalDate today() {
        return LocalDate.now(ZoneOffset.UTC);
    }

    private void payee(String providerId, String state) {
        jdbc.update("""
                INSERT INTO provider_account (platform_code, pp_provider_id, gateway, purpose, status, receiver,
                    receiver_type, masked_reference)
                VALUES ('platform-14', ?, 'PAYPAL', 'RELEASE_PAYEE', ?, 'front-desk@hotel.example', 'EMAIL', '.com')
                ON CONFLICT (platform_code, pp_provider_id, gateway, purpose) DO UPDATE SET status = excluded.status""",
                providerId, state);
    }

    private String key(UUID orderId) {
        return "booking-" + orderId + "-attempt-1";
    }

    private String checkout(UUID orderId, String providerId, LocalDate checkIn) throws Exception {
        return tree(checkoutRequest(orderId, key(orderId), providerId, checkIn).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString()).path("cpPaymentId").asText();
    }

    private ResultActions checkoutRequest(UUID orderId, String key, String providerId, LocalDate checkIn)
            throws Exception {
        Map<String, Object> body = new HashMap<>(Map.of("orderId", orderId, "customerId", customer, "attemptKey", key,
                "purpose", "BOOKING", "paymentProvider", "PAYPAL", "amount", Map.of("amount", 4500, "currency", "USD"),
                "payBy", Instant.now().plusSeconds(600).toString()));
        if (providerId != null) {
            body.put("platformCode", "platform-14");
            body.put("providerId", providerId);
            body.put("checkIn", checkIn.toString());
        }
        return mvc.perform(post("/internal/v1/booking-payments").contentType(MediaType.APPLICATION_JSON)
                .content(json.writeValueAsString(body)));
    }

    private String modeOf(String paymentId) {
        return jdbc.queryForObject("SELECT capture_mode FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId);
    }

    private String intentOf(UUID orderId) {
        String paymentId = jdbc.queryForObject("SELECT payment_id::text FROM payment_transaction "
                + "WHERE purpose_ref_id = ? ORDER BY created_at LIMIT 1", String.class, orderId);
        return intentOf(paymentId, true);
    }

    private String intentOf(String paymentId, boolean unused) {
        return PAYPAL.calls.stream().filter(c -> c.path().equals("/v2/checkout/orders")
                        && ("cp-" + paymentId + "-create").equals(c.requestId())).findFirst()
                .map(c -> tree(c.body()).path("intent").asText()).orElseThrow();
    }

    private ResultActions retry(UUID orderId, String key) throws Exception {
        return mvc.perform(asCustomer(post("/api/v1/bookings/" + orderId + "/payment-attempts"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content("{\"paymentProvider\":\"PAYPAL\"}"));
    }

    private ResultActions refund(String paymentId, String operation, long amount) throws Exception {
        String body = json.writeValueAsString(Map.of("operationId", operation, "orderId", order,
                "amount", Map.of("amount", amount, "currency", "USD"), "reasonCode", "BOOKING_REJECTED"));
        return mvc.perform(post("/internal/v1/booking-payments/" + paymentId + "/refunds")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private void expireHold(String paymentId) {
        jdbc.update("UPDATE payment_transaction SET pay_by = now() - interval '1 second', "
                + "updated_at = now() - interval '1 second' WHERE payment_id = ?::uuid", paymentId);
    }

    private String orderRef(String paymentId) {
        return jdbc.queryForObject("SELECT psp_order_reference FROM payment_transaction WHERE payment_id = ?::uuid",
                String.class, paymentId);
    }

    private String statusOf(String paymentId) {
        return jdbc.queryForObject("SELECT status FROM payment_transaction WHERE payment_id = ?::uuid", String.class,
                paymentId);
    }

    private int events() {
        return jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE topic = 'rs.cp.payment.events' "
                + "AND message_key = ?", Integer.class, order.toString());
    }

    private JsonNode singleEvent() {
        List<String> found = jdbc.queryForList("SELECT envelope::text FROM outbox_event "
                + "WHERE topic = 'rs.cp.payment.events' AND message_key = ?", String.class, order.toString());
        assertThat(found).hasSize(1);
        return tree(found.get(0));
    }

    private void returnFromPayPal(String paymentId) throws Exception {
        mvc.perform(get("/api/v1/payment-callbacks/paypal/return?token=" + orderRef(paymentId)))
                .andExpect(status().isSeeOther());
    }

    private ResultActions webhook(String id, String type, String resource) throws Exception {
        return mvc.perform(post("/api/v1/payment-callbacks/paypal/webhook").contentType(MediaType.APPLICATION_JSON)
                .header("PAYPAL-AUTH-ALGO", "SHA256withRSA")
                .header("PAYPAL-CERT-URL", "https://api-m.sandbox.paypal.com/v1/notifications/certs/CERT-1")
                .header("PAYPAL-TRANSMISSION-ID", UUID.randomUUID().toString())
                .header("PAYPAL-TRANSMISSION-SIG", PayPalStub.VALID_SIGNATURE)
                .header("PAYPAL-TRANSMISSION-TIME", Instant.now().toString())
                .content("{\"id\":\"" + id + "\",\"event_version\":\"1.0\",\"event_type\":\"" + type
                        + "\",\"resource\":" + resource + "}"));
    }

    private String captureResource(String paymentId) {
        String ref = orderRef(paymentId);
        return "{\"id\":\"CAP-" + ref + "\",\"status\":\"COMPLETED\",\"supplementary_data\":{\"related_ids\":"
                + "{\"order_id\":\"" + ref + "\",\"authorization_id\":\"AUTH-" + ref + "\"}}}";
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
