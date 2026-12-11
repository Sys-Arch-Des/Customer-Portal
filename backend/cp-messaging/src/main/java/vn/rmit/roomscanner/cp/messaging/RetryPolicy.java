package vn.rmit.roomscanner.cp.messaging;

import java.time.Duration;

/**
 * Shared retry policy (decision D1, INT-U03): first send plus up to three resends, five-second reply timeout each.
 * When all attempts time out the outcome is UNKNOWN and must be reconciled, never treated as a rejection.
 */
public final class RetryPolicy {
    public static final int MAX_RESENDS = 3;
    public static final Duration REPLY_TIMEOUT = Duration.ofSeconds(5);

    private RetryPolicy() {
    }

    public static boolean canResend(int attempt) {
        return attempt <= MAX_RESENDS;
    }
}
