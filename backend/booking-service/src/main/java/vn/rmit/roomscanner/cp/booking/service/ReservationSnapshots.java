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
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.PaymentMirror;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Snapshot;
import vn.rmit.roomscanner.cp.booking.messaging.BookingEvents;
import vn.rmit.roomscanner.cp.booking.repository.CancellationRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.Reservation;
import vn.rmit.roomscanner.cp.booking.repository.PartnerRequestRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;

/**
 * Applies a PP reservation snapshot from the PP-04 reply, a PP-06b lookup, the PP-05 reply or CP-01, always by the
 * same rule: only a {@code reservationVersion} newer than the stored one counts (PP v0.6 §4.10). The first accepted
 * snapshot also settles an order still waiting for its PP-04 decision, and a {@code CANCELLED_BY_CUSTOMER} snapshot
 * settles the open cancellation request (M2-40). The payment mirror travels with the snapshot and follows the same
 * version rule. Callers hold a transaction and have locked the order.
 */
@Service
public class ReservationSnapshots {

    private static final Logger log = LoggerFactory.getLogger(ReservationSnapshots.class);
    private static final Set<String> STATUSES = Set.of("PENDING", "APPROVED", "CANCELLED_BY_CUSTOMER",
            "CANCELLED_BY_PROVIDER", "COMPLETED");
    /** PP's {@code PaymentOperationStatus} values for the return (PP v0.6 §1.4) plus {@code NOT_REQUIRED}. */
    static final Set<String> RETURN_STATUSES = Set.of("NOT_REQUIRED", "PENDING", "SUCCEEDED", "FAILED",
            "UNSUPPORTED", "UNKNOWN_REQUIRES_RECONCILIATION");
    private static final Set<OrderStatus> AWAITING_DECISION =
            EnumSet.of(OrderStatus.BOOKING_SUBMISSION_PENDING, OrderStatus.RECONCILIATION_REQUIRED);

    private final PaidOrderRepository orders;
    private final PartnerRequestRepository partnerRequests;
    private final QuoteRepository quotes;
    private final CancellationRepository cancellations;
    private final BookingEvents events;
    private final BookingProperties properties;

    public ReservationSnapshots(PaidOrderRepository orders, PartnerRequestRepository partnerRequests,
                                QuoteRepository quotes, CancellationRepository cancellations, BookingEvents events,
                                BookingProperties properties) {
        this.orders = orders;
        this.partnerRequests = partnerRequests;
        this.quotes = quotes;
        this.cancellations = cancellations;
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
        String returnBefore = returnStatus(order.ppPaymentStatus(), order.returnPayoutStatus());
        String returnAfter = returnBefore;
        PaidOrderRepository.PaymentMirror mirror = mirrorOf(order, snapshot.payment());
        if (mirror != null) {
            orders.applyPaymentMirror(order.orderId(), mirror);
            returnAfter = returnStatus(mirror.paymentStatus(), mirror.returnPayoutStatus());
        }
        if ("CANCELLED_BY_CUSTOMER".equals(snapshot.reservationStatus())) {
            // PP cancelled for the customer: an open HTTP-22 request is settled, whichever message came first.
            cancellations.settleOpen(order.orderId(), CancellationRepository.Status.ACCEPTED, null);
        }
        String providerName = order.providerName() != null ? order.providerName() : snapshot.providerName();
        String before = customerStatus(order.reservationStatus());
        String after = customerStatus(snapshot.reservationStatus());
        boolean statusChanged = ("CONFIRMED".equals(after) || "CANCELLED".equals(after)) && !after.equals(before);
        boolean returnChanged = "CANCELLED".equals(after) && "CANCELLED".equals(before) && returnAfter != null
                && !returnAfter.equals(returnBefore);
        if (statusChanged || returnChanged) {
            events.statusChanged(new BookingEvents.StatusChanged(snapshot.bookingId(), order.orderId().toString(),
                    order.customerId().toString(), order.providerId(), providerName, order.checkIn(),
                    order.checkOut(), new Money(order.totalMinor(), order.currency()), after,
                    snapshot.reservationVersion(), returnAfter,
                    snapshot.updatedAt() != null ? snapshot.updatedAt() : Instant.now()));
        }
        events.reviewEligibilityChanged(new BookingEvents.ReviewEligibilityChanged(snapshot.bookingId(),
                order.orderId().toString(), order.customerId().toString(), order.platformCode(), order.providerId(),
                providerName, snapshot.reservationStatus(), eligibility, snapshot.reviewEligibleFrom(),
                snapshot.reservationVersion()));
        return true;
    }

    /**
     * The mirror to store, or null to keep the stored one: PP sent none, or it names another payment than the
     * order's winner (then it is a PP defect and is logged). Values outside CP's columns are dropped.
     */
    private static PaidOrderRepository.PaymentMirror mirrorOf(PaidOrder order, PaymentMirror payment) {
        if (payment == null) {
            return null;
        }
        if (payment.cpPaymentId() != null && order.paymentId() != null
                && !order.paymentId().toString().equals(payment.cpPaymentId())) {
            log.warn("Ignored payment mirror for order {}: cpPaymentId {} is not the winning payment",
                    order.orderId(), payment.cpPaymentId());
            return null;
        }
        String returnPayout = payment.returnPayoutStatus();
        if (returnPayout != null && !RETURN_STATUSES.contains(returnPayout)) {
            log.warn("Order {}: unknown returnPayoutStatus {} stored as null", order.orderId(), returnPayout);
            returnPayout = null;
        }
        return new PaidOrderRepository.PaymentMirror(limit(payment.status(), 40), returnPayout,
                limit(payment.returnPayoutReference(), 100), limit(payment.refundReference(), 100));
    }

    private static String limit(String value, int length) {
        return value == null || value.length() > length ? null : value;
    }

    /**
     * The customer's return payment as one value (§8.16 {@code returnStatus}): the pay-now {@code RETURN_PAYOUT}
     * status when one was requested, else the refund of the capture (escrow, PP v0.6 §4.7) from the transaction
     * status, else {@code NOT_REQUIRED} or null when PP sent no mirror yet.
     */
    static String returnStatus(String paymentStatus, String returnPayoutStatus) {
        if (returnPayoutStatus != null && !"NOT_REQUIRED".equals(returnPayoutStatus)) {
            return returnPayoutStatus;
        }
        if (paymentStatus != null) {
            switch (paymentStatus) {
                case "REFUND_PENDING" -> {
                    return "PENDING";
                }
                case "REFUNDED" -> {
                    return "SUCCEEDED";
                }
                case "REFUND_FAILED" -> {
                    return "FAILED";
                }
                default -> {
                }
            }
        }
        return returnPayoutStatus;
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
