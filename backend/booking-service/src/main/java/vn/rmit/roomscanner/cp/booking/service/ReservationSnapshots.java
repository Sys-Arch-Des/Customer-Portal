package vn.rmit.roomscanner.cp.booking.service;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.booking.config.BookingProperties;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Snapshot;
import vn.rmit.roomscanner.cp.booking.messaging.BookingEvents;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.Reservation;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;

/**
 * Applies a PP reservation snapshot from the PP-04 reply, a PP-06b lookup or CP-01, always by the same rule: only a
 * {@code reservationVersion} newer than the stored one counts (PP v0.6 §4.10). The first accepted snapshot also
 * settles an order still waiting for its PP-04 decision. Callers hold a transaction and have locked the order.
 */
@Service
public class ReservationSnapshots {

    private static final Logger log = LoggerFactory.getLogger(ReservationSnapshots.class);
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "CANCELLED_BY_CUSTOMER",
            "CANCELLED_BY_PROVIDER", "COMPLETED");
    private static final Set<OrderStatus> AWAITING_DECISION =
            EnumSet.of(OrderStatus.BOOKING_SUBMISSION_PENDING, OrderStatus.RECONCILIATION_REQUIRED);

    private final PaidOrderRepository orders;
    private final PartnerRequestRepository partnerRequests;
    private final QuoteRepository quotes;
    private final BookingEvents events;
    private final BookingProperties properties;

    public ReservationSnapshots(PaidOrderRepository orders, PartnerRequestRepository partnerRequests,
                                QuoteRepository quotes, BookingEvents events, BookingProperties properties) {
        this.orders = orders;
        this.partnerRequests = partnerRequests;
        this.quotes = quotes;
        this.events = events;
        this.properties = properties;
    }

    /** Why the snapshot does not belong to this order, or null. */
    String mismatch(PaidOrder order, Snapshot snapshot) {
        if (snapshot.bookingId() == null || snapshot.bookingId().isBlank() || snapshot.bookingId().length() > 64) {
            return "bookingId";
        }
        if (snapshot.reservationVersion() == null || snapshot.reservationVersion() < 1) {
            return "reservationVersion";
        }
        if (snapshot.reservationStatus() == null || !STATUSES.contains(snapshot.reservationStatus())) {
            return "status";
        }
        if (snapshot.platformId() != null && !properties.platformId().equals(snapshot.platformId())) {
            return "platformId";
        }
        if (snapshot.customerId() != null && !order.customerId().toString().equals(snapshot.customerId())) {
            return "customerId";
        }
        if (snapshot.providerId() != null && !order.providerId().equals(snapshot.providerId())) {
            return "providerId";
        }
        if (snapshot.branchId() != null && !order.branchId().equals(snapshot.branchId())) {
            return "branchId";
        }
        if (order.reservationId() != null && !order.reservationId().equals(snapshot.bookingId())) {
            return "bookingId differs from the stored reservation";
        }
        return null;
    }

    /**
     * Applies the snapshot when it is newer. Returns false when it was older, a duplicate or did not match.
     *
     * @param messageId the Kafka message it came in (recorded once in the status history)
     */
    public boolean apply(PaidOrder order, Snapshot snapshot, String messageId) {
        String problem = mismatch(order, snapshot);
        if (problem != null) {
            log.warn("Ignored reservation snapshot for order {}: {} does not match", order.orderId(), problem);
            return false;
        }
        if (snapshot.reservationVersion() <= order.reservationVersion()) {
            return false; // older or repeated (PP v0.6 §4.10)
        }
        if (!AWAITING_DECISION.contains(order.status()) && order.status() != OrderStatus.BOOKING_ACCEPTED) {
            // PP accepts or rejects an order once. An acceptance after a stored rejection is a PP defect.
            log.error("Reservation {} v{} arrived for order {} in {}; not applied", snapshot.bookingId(),
                    snapshot.reservationVersion(), order.orderId(), order.status());
            return false;
        }
        String eligibility = "ELIGIBLE".equals(snapshot.reviewEligibilityStatus()) ? "ELIGIBLE" : "NOT_ELIGIBLE";
        Reservation reservation = new Reservation(snapshot.bookingId(), snapshot.reservationStatus(),
                snapshot.reservationVersion(), eligibility, snapshot.reviewEligibleFrom(), snapshot.propertyTimeZone());
        if (!orders.applyReservation(order.orderId(), reservation, order.reservationStatus(), messageId)) {
            return false;
        }
        if (AWAITING_DECISION.contains(order.status())) {
            orders.move(order.orderId(), order.status(), OrderStatus.BOOKING_ACCEPTED, "PP accepted the order", null);
            partnerRequests.finishOpenForOrder(order.orderId(), "ACCEPTED");
            quotes.markStatus(order.quoteRequestId(), QuoteStatus.CONVERTED, null);
        }
        String providerName = order.providerName() != null ? order.providerName() : snapshot.providerName();
        String before = customerStatus(order.reservationStatus());
        String after = customerStatus(snapshot.reservationStatus());
        if (("CONFIRMED".equals(after) || "CANCELLED".equals(after)) && !after.equals(before)) {
            events.statusChanged(new BookingEvents.StatusChanged(snapshot.bookingId(), order.orderId().toString(),
                    order.customerId().toString(), order.providerId(), providerName, order.checkIn(),
                    order.checkOut(), new Money(order.totalMinor(), order.currency()), after,
                    snapshot.reservationVersion(), snapshot.updatedAt() != null ? snapshot.updatedAt() : Instant.now()));
        }
        events.reviewEligibilityChanged(new BookingEvents.ReviewEligibilityChanged(snapshot.bookingId(),
                order.orderId().toString(), order.customerId().toString(), order.platformCode(), order.providerId(),
                providerName, snapshot.reservationStatus(), eligibility, snapshot.reviewEligibleFrom(),
                snapshot.reservationVersion()));
        return true;
    }

    /** The customer-facing booking status of contract §8.10 for a PP reservation status (null before PP-04). */
    static String customerStatus(String reservationStatus) {
        if (reservationStatus == null) {
            return null;
        }
        return switch (reservationStatus) {
            case "APPROVED" -> "CONFIRMED";
            case "CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER" -> "CANCELLED";
            default -> reservationStatus; // PENDING, COMPLETED
        };
    }

    public static UUID orderIdOf(String value) {
        try {
            return value == null ? null : UUID.fromString(value);
        } catch (IllegalArgumentException notOurs) {
            return null;
        }
    }
}
