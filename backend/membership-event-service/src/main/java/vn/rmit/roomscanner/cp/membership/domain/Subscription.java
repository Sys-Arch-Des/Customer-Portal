package vn.rmit.roomscanner.cp.membership.domain;

import java.time.Instant;
import java.util.UUID;

//One Premium purchase. The payment and the period are {@code null} until a verified payment activates it.
public record Subscription(UUID subscriptionId, UUID customerId, String planCode, long amountMinor, String currency,
                           SubscriptionStatus status, UUID paymentId, Instant periodStart, Instant periodEnd,
                           Instant expiredAt) {
    // {@code periodStart <= now < periodEnd}. Holds even when the expiry job has not run yet.
    public boolean grantsPremiumAt(Instant now) {
        return status == SubscriptionStatus.ACTIVE && !now.isBefore(periodStart) && now.isBefore(periodEnd);
    }
}
