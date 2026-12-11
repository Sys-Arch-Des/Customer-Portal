package vn.rmit.roomscanner.cp.messaging;

import java.time.Duration;
import java.util.Objects;

/**
 * Shared retry policy (decision D1, INT-U03): first send plus up to three resends, five-second reply timeout each.
 * When every attempt times out the outcome is UNKNOWN and must be reconciled, never treated as a rejection.
 *
 * @param maxResends   resends after the first send (3 under D1)
 * @param replyTimeout how long to wait for a reply to one attempt (5 s under D1)
 */
public record RetryPolicy(int maxResends, Duration replyTimeout) {

    public static final RetryPolicy DEFAULT = new RetryPolicy(3, Duration.ofSeconds(5));

    public RetryPolicy {
        if (maxResends < 0) {
            throw new IllegalArgumentException("maxResends must be zero or more");
        }
        Objects.requireNonNull(replyTimeout, "replyTimeout");
        if (replyTimeout.isZero() || replyTimeout.isNegative()) {
            throw new IllegalArgumentException("replyTimeout must be positive");
        }
    }

    /** Whether another resend is allowed after the given attempt (attempts start at 1). */
    public boolean canResend(int attempt) {
        return attempt <= maxResends;
    }

    public int maxAttempts() {
        return maxResends + 1;
    }
}
