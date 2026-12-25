package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.MembershipView;
import vn.rmit.roomscanner.cp.membership.messaging.PaymentEventListener;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

//payment.attempt.succeeded through the listener, the inbox and the real database. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
public class MembershipActivationTests extends MembershipTestDatabase{
    @Autowired
    private PaymentEventListener listener;

    @Autowired
    private MembershipService service;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private EnvelopeCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID customer = UUID.randomUUID();
    private final UUID paymentId = UUID.randomUUID();
    private final Instant paidAt = Instant.now().truncatedTo(ChronoUnit.SECONDS).minusSeconds(60);

    @Test
    void aVerifiedPaymentStartsOneYearOfPremium() {
        UUID purchase = buy();

        receive(succeeded("MEMBERSHIP", purchase, customer, 10_000));

        MembershipView view = service.current(customer);
        assertThat(view.membership()).isEqualTo("PREMIUM");
        assertThat(view.startsAt()).isEqualTo(paidAt);
        assertThat(view.premiumUntil()).isEqualTo(plan().periodEnd(paidAt));
        assertThat(view.amountPaid().amount()).isEqualTo(10_000);
        assertThat(jdbc.queryForObject("SELECT payment_id FROM membership_subscription WHERE subscription_id = ?",
                UUID.class, purchase)).isEqualTo(paymentId);
    }

    @Test
    void aRedeliveredOrRepeatedEventChangesNothing() {
        String event = succeeded("MEMBERSHIP", buy(), customer, 10_000);

        receive(event);
        MembershipView first = service.current(customer);
        receive(event);
        receive(succeeded("MEMBERSHIP", purchaseOf(customer), customer, 10_000));

        assertThat(service.current(customer)).isEqualTo(first);
        assertThat(rows(customer)).isEqualTo(1);
    }

    @Test
    void aPaymentThatDoesNotMatchThePurchaseGrantsNothing() {
        UUID purchase = buy();
        UUID other = UUID.randomUUID();

        receive(succeeded("MEMBERSHIP", purchase, customer, 100));
        receive(succeeded("MEMBERSHIP", purchase, other, 10_000));
        receive(succeeded("MEMBERSHIP", UUID.randomUUID(), customer, 10_000));

        assertThat(service.current(customer).membership()).isEqualTo("STANDARD");
        assertThat(service.current(other).membership()).isEqualTo("STANDARD");
    }

    @Test
    void bookingPaymentsAndUnreadableMessagesAreSkipped() {
        UUID purchase = buy();

        receive(succeeded("BOOKING", purchase, customer, 10_000));
        receive("not json");
        receive(codec.encode(KafkaEnvelope.event("payment.attempt.succeeded", "c-1", Map.of("purpose", "MEMBERSHIP"))));
        receive(codec.encode(KafkaEnvelope.event("payment.attempt.failed", "c-1",
                Map.of("purpose", "MEMBERSHIP", "purposeRefId", purchase))));

        assertThat(service.current(customer).membership()).isEqualTo("STANDARD");
    }

    @Test
    void aNewYearReplacesOneThatEndedBeforeTheExpiryJobRan() {
        UUID old = buy();
        Instant ended = paidAt.minus(Duration.ofDays(1));
        memberships.activate(old, UUID.randomUUID(), ended.minus(Duration.ofDays(365)), ended);
        UUID renewed = buy();

        receive(succeeded("MEMBERSHIP", renewed, customer, 10_000));

        assertThat(service.current(customer).startsAt()).isEqualTo(paidAt);
        assertThat(status(old)).isEqualTo("EXPIRED");
        assertThat(status(renewed)).isEqualTo("ACTIVE");
    }

    @Test
    void aPlanTakenOffSaleIsStillGrantedToWhoeverPaid() {
        UUID purchase = buy();
        jdbc.update("UPDATE membership_plan SET is_active = false");
        try {
            receive(succeeded("MEMBERSHIP", purchase, customer, 10_000));
        } finally {
            jdbc.update("UPDATE membership_plan SET is_active = true");
        }

        assertThat(service.current(customer).membership()).isEqualTo("PREMIUM");
    }

    private void receive(String json) {
        listener.onMessage(json);
    }

    private String succeeded(String purpose, UUID purchase, UUID payer, long amount) {
        return codec.encode(KafkaEnvelope.event("payment.attempt.succeeded", paymentId.toString(), Map.of(
                "paymentId", paymentId, "purpose", purpose, "purposeRefId", purchase, "customerId", payer,
                "paymentStatus", "SUCCEEDED", "amount", Map.of("amount", amount, "currency", "USD"),
                "paidAt", paidAt.toString())));
    }

    private UUID buy() {
        UUID purchase = UUID.randomUUID();
        assertThat(memberships.insertPending(purchase, customer, plan())).isTrue();
        return purchase;
    }

    private MembershipPlan plan() {
        return memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
    }

    private UUID purchaseOf(UUID customerId) {
        return jdbc.queryForObject("SELECT subscription_id FROM membership_subscription WHERE customer_id = ?",
                UUID.class, customerId);
    }

    private int rows(UUID customerId) {
        return jdbc.queryForObject("SELECT count(*) FROM membership_subscription WHERE customer_id = ?",
                Integer.class, customerId);
    }

    private String status(UUID purchase) {
        return jdbc.queryForObject("SELECT status FROM membership_subscription WHERE subscription_id = ?",
                String.class, purchase);
    }
}
