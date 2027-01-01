package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.domain.SubscriptionStatus;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;
import vn.rmit.roomscanner.cp.membership.messaging.MembershipEvents;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

// Grants Premium, and only for a payment that Payment verified with PayPal (CP-SUB-S01).
@Service
public class ActivationService {

    // The fields of {@code payment.attempt.succeeded} that Membership uses.
    public record PaymentSucceeded(UUID paymentId, String purpose, UUID purposeRefId, UUID customerId, Money amount,
                                   Instant paidAt) {
    }

    private static final Logger log = LoggerFactory.getLogger(ActivationService.class);

    private final MembershipRepository memberships;
    private final ExpiryService expiry;
    private final MembershipEvents events;
    private final Clock clock;

    public ActivationService(MembershipRepository memberships, ExpiryService expiry, MembershipEvents events,
                             Clock clock) {
        this.memberships = memberships;
        this.expiry = expiry;
        this.events = events;
        this.clock = clock;
    }

    /* Starts the paid year at the moment of payment. Runs inside the caller's inbox transaction. A payment that does
     * not match its purchase grants nothing and is logged as an error, because the customer was charged.
     */
    public void activate(PaymentSucceeded payment) {
        Subscription purchase = memberships.lock(payment.purposeRefId()).orElse(null);
        if (purchase == null) {
            log.error("Payment {} names unknown membership purchase {}", payment.paymentId(), payment.purposeRefId());
            return;
        }
        if (purchase.status() != SubscriptionStatus.PENDING) {
            if (!payment.paymentId().equals(purchase.paymentId())) {
                log.error("Payment {} paid membership purchase {} a second time", payment.paymentId(),
                        purchase.subscriptionId());
            }
            return;
        }
        if (!purchase.customerId().equals(payment.customerId())
                || !new Money(purchase.amountMinor(), purchase.currency()).equals(payment.amount())) {
            log.error("Payment {} does not match the customer or price of membership purchase {}",
                    payment.paymentId(), purchase.subscriptionId());
            return;
        }
        Instant now = clock.instant();
        // PayPal's clock may be slightly ahead; Premium must not start in the future.
        Instant start = payment.paidAt() == null || payment.paidAt().isAfter(now) ? now : payment.paidAt();
        MembershipPlan plan = memberships.findPlan(purchase.planCode()).orElseThrow();
        // A year that has ended but was not swept yet would block the new one.
        memberships.lockActive(purchase.customerId()).ifPresent(old -> expiry.expire(old, now));
        Instant end = plan.periodEnd(start);
        memberships.activate(purchase.subscriptionId(), payment.paymentId(), start, end);
        events.activated(purchase, start, end, now);
        log.info("Membership purchase {} is active until {}", purchase.subscriptionId(), end);
    }
}