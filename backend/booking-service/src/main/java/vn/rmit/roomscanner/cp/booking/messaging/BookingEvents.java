package vn.rmit.roomscanner.cp.booking.messaging;

import java.time.Instant;
import java.time.LocalDate;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/**
 * CP-internal events on {@code rs.cp.booking.events}, keyed by PP's {@code bookingId} (CP contract §8.16). PP never
 * reads this topic. Both are written to the outbox in the transaction that stores the CP-01 snapshot, so an event
 * exists exactly when the snapshot was applied.
 */
@Component
public class BookingEvents {

    public static final String TOPIC = "rs.cp.booking.events";
    public static final String STATUS_CHANGED = "booking.status.changed";
    public static final String REVIEW_ELIGIBILITY_CHANGED = "booking.review.eligibility.changed";

    /**
     * §8.16, for Notification: when the customer-facing status becomes CONFIRMED or CANCELLED, and again for a
     * CANCELLED booking whenever its {@code returnStatus} changes (M2-40; status stays CANCELLED, higher version).
     * {@code returnStatus} is the customer's return payment ({@code NOT_REQUIRED}, {@code PENDING},
     * {@code SUCCEEDED}, {@code FAILED}, {@code UNSUPPORTED}, {@code UNKNOWN_REQUIRES_RECONCILIATION}), or null
     * while PP has sent no payment mirror.
     */
    public record StatusChanged(String bookingId, String orderId, String customerId, String providerId,
                                String providerName, LocalDate checkIn, LocalDate checkOut, Money total, String status,
                                long reservationVersion, String returnStatus, Instant occurredAt) {
    }

    /** For Rating's {@code review_eligibility} (CP-RATING-S01): every applied snapshot, newer version wins. */
    public record ReviewEligibilityChanged(String bookingId, String orderId, String customerId, String platformId,
                                           String providerId, String providerName, String reservationStatus,
                                           String reviewEligibilityStatus, Instant reviewEligibleFrom,
                                           long reservationVersion) {
    }

    private final OutboxWriter outbox;

    public BookingEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    public void statusChanged(StatusChanged event) {
        outbox.enqueue(TOPIC, event.bookingId(), KafkaEnvelope.event(STATUS_CHANGED, event.bookingId(), event));
    }

    public void reviewEligibilityChanged(ReviewEligibilityChanged event) {
        outbox.enqueue(TOPIC, event.bookingId(),
                KafkaEnvelope.event(REVIEW_ELIGIBILITY_CHANGED, event.bookingId(), event));
    }
}
