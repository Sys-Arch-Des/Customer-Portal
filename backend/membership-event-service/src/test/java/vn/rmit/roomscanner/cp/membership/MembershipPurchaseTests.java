package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.Checkout;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRefused;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRequest;

//HTTP-10 with the real database; Payment is played by a mock.
@AutoConfigureMockMvc
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class MembershipPurchaseTests extends MembershipTestDatabase {
    private static final String PAYPAL = "{\"paymentProvider\":\"PAYPAL\"}";
    private static final String URL = "https://www.sandbox.paypal.com/checkoutnow?token=ORDER-1";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper json;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private TransactionTemplate transaction;

    @MockitoBean
    private PaymentCheckouts payments;

    private final UUID customer = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();

    @Test
    void opensACheckoutForOneHundredDollarsAndStaysStandard() throws Exception {
        paymentOpens();

        MockHttpServletResponse response = purchase(PAYPAL);

        assertThat(response.getStatus()).isEqualTo(202);
        JsonNode data = json.readTree(response.getContentAsString()).get("data");
        CheckoutRequest sent = requests().get(0);
        assertThat(data.get("purchaseId").asText()).isEqualTo(sent.purposeRefId().toString());
        assertThat(data.get("paymentId").asText()).isEqualTo(paymentId.toString());
        assertThat(data.get("membership").asText()).isEqualTo("STANDARD");
        assertThat(data.get("paymentStatus").asText()).isEqualTo("PAYER_ACTION_REQUIRED");
        assertThat(data.at("/baseAmount/amount").asLong()).isEqualTo(10_000);
        assertThat(data.at("/gatewayAmount/currency").asText()).isEqualTo("USD");
        assertThat(data.get("fxQuote").isNull()).isTrue();
        assertThat(data.get("checkoutUrl").asText()).isEqualTo(URL);
        assertThat(sent.purpose()).isEqualTo("MEMBERSHIP");
        assertThat(sent.customerId()).isEqualTo(customer);
        assertThat(sent.amount().amount()).isEqualTo(10_000);
        assertThat(sent.payBy()).isAfter(Instant.now());
        assertThat(memberships.findEffective(customer, Instant.now())).isEmpty();
    }

    @Test
    void askingAgainSendsTheSameAttempt() throws Exception {
        paymentOpens();

        purchase(PAYPAL);
        purchase(PAYPAL);

        assertThat(requests()).hasSize(2);
        assertThat(requests().get(1)).isEqualTo(requests().get(0));
    }

    @Test
    void aFailedOrCancelledAttemptIsFollowedByANewOneOfTheSamePurchase() throws Exception {
        when(payments.open(any()))
                .thenThrow(new CheckoutRefused("PAYMENT_ATTEMPT_CLOSED", "The payment was cancelled."))
                .thenAnswer(call -> checkout(call.getArgument(0)));

        assertThat(purchase(PAYPAL).getStatus()).isEqualTo(202);

        List<CheckoutRequest> sent = requests();
        assertThat(sent).hasSize(2);
        assertThat(sent.get(1).purposeRefId()).isEqualTo(sent.get(0).purposeRefId());
        assertThat(sent.get(1).attemptKey()).isNotEqualTo(sent.get(0).attemptKey());
    }

    @Test
    void anExpiredCheckoutIsReplaced() throws Exception {
        paymentOpens();
        purchase(PAYPAL);
        jdbc.update("UPDATE membership_subscription SET pay_by = now() - interval '1 second' WHERE customer_id = ?",
                customer);

        purchase(PAYPAL);

        assertThat(requests().get(1).attemptKey()).isNotEqualTo(requests().get(0).attemptKey());
        assertThat(requests().get(1).payBy()).isAfter(Instant.now());
    }

    @Test
    void refusalsKeepTheirCode() throws Exception {
        when(payments.open(any()))
                .thenThrow(new CheckoutRefused("PAYMENT_PROVIDER_NOT_SUPPORTED", "Not offered."));
        assertError(purchase("{\"paymentProvider\":\"VNPAY\"}"), 422, "PAYMENT_PROVIDER_NOT_SUPPORTED");
    }

    @Test
    void aPaidPurchaseThatIsNotActiveYetCannotBePaidTwice() throws Exception {
        when(payments.open(any())).thenThrow(new CheckoutRefused("PAYMENT_ALREADY_SUCCEEDED", "Already paid."));
        assertError(purchase(PAYPAL), 409, "PAYMENT_ALREADY_SUCCEEDED");
    }

    @Test
    void anUnknownOutcomeIsRetryableWithTheSameAttempt() throws Exception {
        when(payments.open(any()))
                .thenThrow(new MembershipException(HttpStatus.SERVICE_UNAVAILABLE,
                        "PAYMENT_TEMPORARILY_UNAVAILABLE", "Try again."))
                .thenAnswer(call -> checkout(call.getArgument(0)));

        MockHttpServletResponse first = purchase(PAYPAL);
        assertError(first, 503, "PAYMENT_TEMPORARILY_UNAVAILABLE");
        assertThat(first.getHeader("Retry-After")).isEqualTo("10");
        assertThat(purchase(PAYPAL).getStatus()).isEqualTo(202);
        assertThat(requests().get(1)).isEqualTo(requests().get(0));
    }

    @Test
    void anActivePremiumCustomerCannotBuyAgain() throws Exception {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        UUID paid = UUID.randomUUID();
        Instant start = Instant.now().minusSeconds(60);
        memberships.insertPending(paid, customer, plan);
        memberships.activate(paid, UUID.randomUUID(), start, plan.periodEnd(start));

        assertError(purchase(PAYPAL), 409, "PREMIUM_ALREADY_ACTIVE");
        verifyNoInteractions(payments);
    }

    @Test
    void aPurchaseRacingTheActivationNeverOpensASecondCheckout() throws Exception {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        UUID paid = UUID.randomUUID();
        Instant start = Instant.now().minusSeconds(60);
        memberships.insertPending(paid, customer, plan);

        try (ExecutorService otherThread = Executors.newSingleThreadExecutor()) {
            // The activation is written but not committed: the purchase still sees Standard, then waits at its insert.
            Future<MockHttpServletResponse> request = transaction.execute(status -> {
                memberships.activate(paid, UUID.randomUUID(), start, plan.periodEnd(start));
                Future<MockHttpServletResponse> racing = otherThread.submit(() -> purchase(PAYPAL));
                awaitBlockedPurchase();
                return racing;
            });
            assertError(request.get(10, TimeUnit.SECONDS), 409, "PREMIUM_ALREADY_ACTIVE");
        }

        verifyNoInteractions(payments);
        assertThat(jdbc.queryForList("SELECT status FROM membership_subscription WHERE customer_id = ?",
                String.class, customer)).containsExactly("ACTIVE");
    }

    // True once another session waits for a lock held by this transaction.
    private void awaitBlockedPurchase() {
        Instant deadline = Instant.now().plusSeconds(10);
        while (!Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM pg_locks WHERE NOT granted "
                + "AND pg_backend_pid() = ANY (pg_blocking_pids(pid)))", Boolean.class))) {
            assertThat(Instant.now()).as("the purchase reached its insert").isBefore(deadline);
            LockSupport.parkNanos(20_000_000);
        }
    }

    @Test
    void aMissingProviderOrBodyIsRefused() throws Exception {
        assertError(purchase("{}"), 400, "VALIDATION_ERROR");
        assertError(purchase("not json"), 400, "VALIDATION_ERROR");
        assertThat(mvc.perform(post("/api/v1/memberships/purchases").contentType(MediaType.APPLICATION_JSON)
                .content(PAYPAL)).andReturn().getResponse().getStatus()).isEqualTo(401);
        verifyNoInteractions(payments);
    }

    private void paymentOpens() {
        when(payments.open(any())).thenAnswer(call -> checkout(call.getArgument(0)));
    }

    private Checkout checkout(CheckoutRequest request) {
        return new Checkout(paymentId, request.paymentProvider(), "PAYER_ACTION_REQUIRED", URL, request.payBy());
    }

    private List<CheckoutRequest> requests() {
        ArgumentCaptor<CheckoutRequest> sent = ArgumentCaptor.forClass(CheckoutRequest.class);
        verify(payments, atLeastOnce()).open(sent.capture());
        return sent.getAllValues();
    }

    private MockHttpServletResponse purchase(String body) throws Exception {
        return mvc.perform(post("/api/v1/memberships/purchases").contentType(MediaType.APPLICATION_JSON).content(body)
                .header("X-User-Id", customer).header("X-User-Role", "CUSTOMER")).andReturn().getResponse();
    }

    private void assertError(MockHttpServletResponse response, int status, String code) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(json.readTree(response.getContentAsString()).at("/error/code").asText()).isEqualTo(code);
    }
}
