package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.messaging.PaymentEventListener;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.service.ExpiryService;
import vn.rmit.roomscanner.cp.membership.service.MembershipService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;

//CP-SUB-S02: the end of a paid year, and the events that make Notification send the Premium emails. */
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false",
        "cp.membership.expiry-sweep=1h"})
public class MembershipExpiryTests extends MembershipTestDatabase{
    @Autowired
    private ExpiryService expiry;

    @Autowired
    private PaymentEventListener payments;

    @Autowired
    private MembershipService service;

    @Autowired
    private MembershipRepository memberships;

    @Autowired
    private EnvelopeCodec codec;

    @Autowired
    private JdbcTemplate jdbc;

    private final UUID customer = UUID.randomUUID();
    private final Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);

    @Test
    void anEndedYearExpiresAndIsAnnouncedOnce() {
        UUID purchase = active(now.minus(Duration.ofDays(366)), now.minusSeconds(60));

        expiry.sweep();
        expiry.sweep();

        assertThat(service.current(customer).membership()).isEqualTo("STANDARD");
        assertThat(status(purchase)).isEqualTo("EXPIRED");
        assertThat(announced()).containsExactly("EXPIRED");
    }

    @Test
    void aRunningYearIsLeftAlone() {
        UUID purchase = active(now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(364)));

        expiry.sweep();

        assertThat(status(purchase)).isEqualTo("ACTIVE");
        assertThat(announced()).isEmpty();
    }

    @Test
    void aVerifiedPaymentIsAnnouncedOnceWithItsPeriodAndAmount() {
        UUID purchase = buy();
        String event = codec.encode(KafkaEnvelope.event("payment.attempt.succeeded", "c-1", Map.of(
                "paymentId", UUID.randomUUID(), "purpose", "MEMBERSHIP", "purposeRefId", purchase,
                "customerId", customer, "amount", Map.of("amount", 10_000, "currency", "USD"),
                "paidAt", now.toString())));

        payments.onMessage(event);
        payments.onMessage(event);

        assertThat(announced()).containsExactly("ACTIVE");
        Map<String, Object> payload = jdbc.queryForMap("SELECT envelope #>> '{payload,subscriptionId}' AS id, "
                + "envelope #>> '{payload,periodEnd}' AS until, envelope #>> '{payload,amount,amount}' AS amount "
                + "FROM outbox_event WHERE topic = 'rs.cp.membership.events' AND message_key = ?", customer.toString());
        assertThat(payload).containsEntry("id", purchase.toString()).containsEntry("amount", "10000")
                .containsEntry("until", plan().periodEnd(now).toString());
    }

    private List<String> announced() {
        return jdbc.queryForList("SELECT envelope #>> '{payload,status}' FROM outbox_event "
                + "WHERE topic = 'rs.cp.membership.events' AND message_key = ?", String.class, customer.toString());
    }

    private UUID active(Instant start, Instant end) {
        UUID purchase = buy();
        assertThat(memberships.activate(purchase, UUID.randomUUID(), start, end)).isTrue();
        return purchase;
    }

    private UUID buy() {
        UUID purchase = UUID.randomUUID();
        assertThat(memberships.insertPending(purchase, customer, plan())).isTrue();
        return purchase;
    }

    private MembershipPlan plan() {
        return memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
    }

    private String status(UUID purchase) {
        return jdbc.queryForObject("SELECT status FROM membership_subscription WHERE subscription_id = ?",
                String.class, purchase);
    }
}
