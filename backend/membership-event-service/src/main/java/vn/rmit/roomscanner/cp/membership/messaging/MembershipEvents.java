package vn.rmit.roomscanner.cp.membership.messaging;

import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/* CP-internal events on {@code rs.cp.membership.events}, keyed by customer so that one customer's changes stay in
 * order. They are written to the outbox in the transaction that changes the subscription, so a broker outage delays an
 * event but never loses it.
 */
@Component
public class MembershipEvents {
    public static final String TOPIC = "rs.cp.membership.events";
    public static final String STATUS_CHANGED = "membership.status.changed";

    //For Notification: {@code status} is ACTIVE after a verified payment and EXPIRED once the paid year ended. 
    public record StatusChanged(UUID subscriptionId, UUID customerId, String status, Instant periodStart,
                                Instant periodEnd, Money amount, Instant occurredAt) {
    }

    private final OutboxWriter outbox;

    public MembershipEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    public void activated(Subscription purchase, Instant periodStart, Instant periodEnd, Instant now) {
        publish(purchase, "ACTIVE", periodStart, periodEnd, now);
    }

    public void expired(Subscription ended, Instant now) {
        publish(ended, "EXPIRED", ended.periodStart(), ended.periodEnd(), now);
    }

    private void publish(Subscription subscription, String status, Instant start, Instant end, Instant now) {
        outbox.enqueue(TOPIC, subscription.customerId().toString(), KafkaEnvelope.event(STATUS_CHANGED,
                subscription.subscriptionId().toString(), new StatusChanged(subscription.subscriptionId(),
                        subscription.customerId(), status, start, end,
                        new Money(subscription.amountMinor(), subscription.currency()), now)));
    }
}
