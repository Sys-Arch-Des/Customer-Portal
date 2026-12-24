package vn.rmit.roomscanner.cp.payment.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Contract §1.4 {@code PaymentTransactionStatus} with the pay-now moves of M2-19 and the escrow moves of M2-41. A
 * move that is not listed is refused, so a webhook or a late reply can never turn a final state into another one. A
 * verified capture may still leave {@code UNKNOWN_REQUIRES_RECONCILIATION} for {@code SUCCEEDED} (pay-now) or
 * {@code CAPTURED_HELD} (escrow), because a real charge is never ignored, but nothing ever reaches either without
 * one. {@code UNKNOWN_REQUIRES_RECONCILIATION → EXPIRED} is only taken after PayPal confirmed that an escrow
 * authorization was voided (or that none exists), never by the clock alone.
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
            PAYER_ACTION_REQUIRED, EnumSet.of(PAYMENT_PENDING, SUCCEEDED, CAPTURED_HELD, FAILED, EXPIRED,
                    UNKNOWN_REQUIRES_RECONCILIATION),
            PAYMENT_PENDING, EnumSet.of(SUCCEEDED, CAPTURED_HELD, FAILED, UNKNOWN_REQUIRES_RECONCILIATION),
            UNKNOWN_REQUIRES_RECONCILIATION, EnumSet.of(PAYER_ACTION_REQUIRED, PAYMENT_PENDING, SUCCEEDED,
                    CAPTURED_HELD, FAILED, EXPIRED),
            // M2-30: the winning capture of a booking PP rejected is refunded once (contract §8.6).
            SUCCEEDED, EnumSet.of(REFUND_PENDING),
            // M2-41: escrow funds held in the platform account are returned by a refund of the capture (ESCROW.md
            // rule 4). RELEASE to the provider joins with the release card.
            CAPTURED_HELD, EnumSet.of(REFUND_PENDING),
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
