package vn.rmit.roomscanner.cp.booking.domain;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * CP order status (API contract §8.10, dimension 1). Reservation and payment states are tracked
 * separately. M2-20 creates orders in {@link #PAYMENT_PENDING}; later tasks drive the other moves.
 */
public enum OrderStatus {
    PAYMENT_PENDING,
    PAYMENT_VERIFIED,
    BOOKING_SUBMISSION_PENDING,
    BOOKING_ACCEPTED,
    BOOKING_REJECTED,
    COMPENSATION_PENDING,
    COMPENSATED,
    COMPENSATION_FAILED,
    RECONCILIATION_REQUIRED;

    private static final Map<OrderStatus, Set<OrderStatus>> NEXT = Map.of(
            // The winning payment attempt is verified (M2-30); unpaid orders stay here until closed.
            PAYMENT_PENDING, EnumSet.of(PAYMENT_VERIFIED),
            // PP-04 is queued once for the winning attempt.
            PAYMENT_VERIFIED, EnumSet.of(BOOKING_SUBMISSION_PENDING),
            // A definitive PP-04 reply, or no reply after every resend (D21).
            BOOKING_SUBMISSION_PENDING, EnumSet.of(BOOKING_ACCEPTED, BOOKING_REJECTED, RECONCILIATION_REQUIRED),
            // PP-06b returns the stored decision; UNKNOWN keeps the order here.
            RECONCILIATION_REQUIRED, EnumSet.of(BOOKING_ACCEPTED, BOOKING_REJECTED),
            // Only a definitive rejection is compensated (§8.6).
            BOOKING_REJECTED, EnumSet.of(COMPENSATION_PENDING),
            COMPENSATION_PENDING, EnumSet.of(COMPENSATED, COMPENSATION_FAILED),
            COMPENSATION_FAILED, EnumSet.of(COMPENSATION_PENDING),
            BOOKING_ACCEPTED, EnumSet.noneOf(OrderStatus.class),
            COMPENSATED, EnumSet.noneOf(OrderStatus.class));

    public boolean canMoveTo(OrderStatus next) {
        return NEXT.get(this).contains(next);
    }

    /** Throws when the move is not part of the agreed order lifecycle. */
    public OrderStatus moveTo(OrderStatus next) {
        if (!canMoveTo(next)) {
            throw new IllegalStateException("Order cannot move from " + this + " to " + next);
        }
        return next;
    }
}
