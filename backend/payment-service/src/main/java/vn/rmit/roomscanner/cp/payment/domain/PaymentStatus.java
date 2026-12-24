package vn.rmit.roomscanner.cp.payment.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Contract §1.4 {@code PaymentTransactionStatus} and the pay-now moves of M2-19. A move that is not listed is
 * refused, so a webhook or a late reply can never turn a final state into another one. A verified capture may
 * still leave {@code UNKNOWN_REQUIRES_RECONCILIATION} for {@code SUCCEEDED}, because a real charge is never
 * ignored, but nothing ever reaches {@code SUCCEEDED} without one.
 */
public enum PaymentStatus {
    CREATED,
    PAYER_ACTION_REQUIRED,
    PAYMENT_PENDING,
    SUCCEEDED,
    CAPTURED_HELD,
    FAILED,
    EXPIRED,
    VOID_PENDING,
    VOIDED,
    REFUND_PENDING,
    REFUNDED,
    REFUND_FAILED,
    UNKNOWN_REQUIRES_RECONCILIATION;

    /** Statuses that block another attempt for the same order (index {@code payment_transaction_one_open}). */
    public static final Set<PaymentStatus> OPEN =
            EnumSet.of(CREATED, PAYER_ACTION_REQUIRED, PAYMENT_PENDING, UNKNOWN_REQUIRES_RECONCILIATION);

    private static final Map<PaymentStatus, Set<PaymentStatus>> MOVES = Map.of(
            CREATED, EnumSet.of(PAYER_ACTION_REQUIRED, FAILED, EXPIRED),
            PAYER_ACTION_REQUIRED, EnumSet.of(PAYMENT_PENDING, SUCCEEDED, FAILED, EXPIRED,
                    UNKNOWN_REQUIRES_RECONCILIATION),
            PAYMENT_PENDING, EnumSet.of(SUCCEEDED, FAILED, UNKNOWN_REQUIRES_RECONCILIATION),
            UNKNOWN_REQUIRES_RECONCILIATION, EnumSet.of(PAYER_ACTION_REQUIRED, PAYMENT_PENDING, SUCCEEDED, FAILED),
            // M2-30: the winning capture of a booking PP rejected is refunded once (contract §8.6).
            SUCCEEDED, EnumSet.of(REFUND_PENDING),
            REFUND_PENDING, EnumSet.of(REFUNDED, REFUND_FAILED));

    public boolean canMoveTo(PaymentStatus next) {
        return MOVES.getOrDefault(this, Set.of()).contains(next);
    }

    /**
     * Contract §8.4 "Late/duplicate successful callback": a charge the PSP confirms for an attempt CP closed as
     * {@code FAILED} or {@code EXPIRED} is still recorded ({@code → SUCCEEDED}), as the winner or as a late success
     * to refund. Only {@code SettlementService.recordLateCapture} uses this, after it has read the capture from the
     * PSP and checked its order, amount and currency. {@link #canMoveTo} keeps refusing the move, so no webhook
     * body, return or sweep can reopen a final state.
     */
    public boolean acceptsVerifiedLateCapture() {
        return this == FAILED || this == EXPIRED;
    }

    public boolean open() {
        return OPEN.contains(this);
    }
}
