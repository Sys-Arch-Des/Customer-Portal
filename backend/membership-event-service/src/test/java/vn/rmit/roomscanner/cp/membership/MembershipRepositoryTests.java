package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.domain.SubscriptionStatus;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
public class MembershipRepositoryTests extends MembershipTestDatabase {
    private static final Instant BOUGHT = Instant.parse("2026-11-10T02:00:00Z");
    private static final Instant ENDS = Instant.parse("2027-11-10T02:00:00Z");

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void premiumCostsOneHundredDollarsForOneYear() {
        MembershipPlan plan = plan();

        assertThat(plan.priceMinor()).isEqualTo(10_000);
        assertThat(plan.currency()).isEqualTo("USD");
        assertThat(plan.periodEnd(BOUGHT)).isEqualTo(ENDS);
    }

    @Test
    void anUnpaidPurchaseGrantsNothing() {
        UUID customer = UUID.randomUUID();
        UUID purchase = buy(customer);

        assertThat(memberships.findEffective(customer, BOUGHT)).isEmpty();
        assertThat(memberships.findPending(customer)).get().satisfies(pending -> {
            assertThat(pending.subscriptionId()).isEqualTo(purchase);
            assertThat(pending.status()).isEqualTo(SubscriptionStatus.PENDING);
            assertThat(pending.amountMinor()).isEqualTo(10_000);
            assertThat(pending.grantsPremiumAt(BOUGHT)).isFalse();
        });
    }

    @Test
    void aCustomerHasOnlyOneOpenPurchase() {
        UUID customer = UUID.randomUUID();
        UUID first = buy(customer);

        assertThat(memberships.insertPending(UUID.randomUUID(), customer, plan())).isFalse();
        assertThat(memberships.findPending(customer)).get()
                .extracting(Subscription::subscriptionId).isEqualTo(first);
    }

    @Test
    void premiumHoldsFromTheStartUntilJustBeforeTheEnd() {
        UUID customer = UUID.randomUUID();
        UUID purchase = buy(customer);

        assertThat(memberships.activate(purchase, UUID.randomUUID(), BOUGHT, ENDS)).isTrue();

        assertThat(memberships.findEffective(customer, BOUGHT.minusSeconds(1))).isEmpty();
        assertThat(memberships.findEffective(customer, BOUGHT)).isPresent();
        assertThat(memberships.findEffective(customer, ENDS.minusSeconds(1))).isPresent();
        assertThat(memberships.findEffective(customer, ENDS)).as("ended, before the expiry job ran").isEmpty();
    }

    @Test
    void aPurchaseIsActivatedOnlyOnce() {
        UUID customer = UUID.randomUUID();
        UUID purchase = buy(customer);
        UUID payment = UUID.randomUUID();

        assertThat(memberships.activate(purchase, payment, BOUGHT, ENDS)).isTrue();
        assertThat(memberships.activate(purchase, UUID.randomUUID(), ENDS, ENDS.plusSeconds(60))).isFalse();

        assertThat(memberships.findEffective(customer, BOUGHT)).get().satisfies(active -> {
            assertThat(active.paymentId()).isEqualTo(payment);
            assertThat(active.periodEnd()).isEqualTo(ENDS);
        });
    }

    @Test
    void expiryWaitsForThePeriodEndAndRunsOnce() {
        UUID purchase = buy(UUID.randomUUID());
        memberships.activate(purchase, UUID.randomUUID(), BOUGHT, ENDS);

        assertThat(memberships.expire(purchase, ENDS.minusSeconds(1))).isFalse();
        assertThat(memberships.expire(purchase, ENDS)).isTrue();
        assertThat(memberships.expire(purchase, ENDS)).isFalse();
    }

    @Test
    void anExpiredCustomerCanBuyANewPeriod() {
        UUID customer = UUID.randomUUID();
        UUID old = buy(customer);
        memberships.activate(old, UUID.randomUUID(), BOUGHT, ENDS);
        memberships.expire(old, ENDS);

        Instant again = Instant.parse("2027-11-15T02:00:00Z");
        UUID renewed = buy(customer);
        memberships.activate(renewed, UUID.randomUUID(), again, plan().periodEnd(again));

        assertThat(memberships.findEffective(customer, again)).get().satisfies(active -> {
            assertThat(active.subscriptionId()).isEqualTo(renewed);
            assertThat(active.periodEnd()).isEqualTo(Instant.parse("2028-11-15T02:00:00Z"));
        });
    }

    @Test
    void theDatabaseRefusesASecondActiveSubscription() {
        UUID customer = UUID.randomUUID();
        memberships.activate(buy(customer), UUID.randomUUID(), BOUGHT, ENDS);
        UUID second = buy(customer);

        assertThatThrownBy(() -> memberships.activate(second, UUID.randomUUID(), BOUGHT, ENDS))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void theDatabaseRefusesPremiumWithoutAPayment() {
        UUID purchase = buy(UUID.randomUUID());

        assertThatThrownBy(() -> jdbc.update("""
                UPDATE membership_subscription
                SET status = 'ACTIVE', period_start = now(), period_end = now() + interval '1 year'
                WHERE subscription_id = ?""", purchase))
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    private UUID buy(UUID customer) {
        UUID purchase = UUID.randomUUID();
        assertThat(memberships.insertPending(purchase, customer, plan())).isTrue();
        return purchase;
    }

    private MembershipPlan plan() {
        return memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
    }
}
