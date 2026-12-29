package vn.rmit.roomscanner.cp.booking.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** Kafka payloads exchanged with PP Booking (PP v0.6 §4.3 PP-08 and §4.4 PP-10). */
public final class PartnerPayloads {
    private PartnerPayloads() {
    }

    public record Money(Long amount, String currency) {
    }

    /** {@code booking.quote.request}. {@code platformId} is CP's own platform code. */
    public record QuoteRequest(String quoteRequestId, String customerId, String platformId, String roomId,
                               LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children) {
    }

    /** {@code booking.quote.response} data. Every echo is checked against the request before it is trusted. */
    public record QuoteReply(String quoteId, String quoteRequestId, String platformId, String providerId,
                             String branchId, String roomId, LocalDate checkIn, LocalDate checkOut, Integer quantity,
                             Integer adults, Integer children, String membership, String discountPackageId,
                             Money subtotalAmount, Money discountAmount, Money totalAmount, Instant expiresAt,
                             String inventoryHoldStatus, String providerName, String roomName) {
    }

    /** {@code booking.quote.release.request}. */
    public record ReleaseRequest(String quoteId, String quoteRequestId, String customerId, String reasonCode,
                                 String idempotencyKey) {
    }

    /** {@code booking.quote.release.response} data: {@code HELD|CONVERTED|EXPIRED|RELEASED}. */
    public record ReleaseReply(String quoteId, String holdStatus) {
    }

    /** {@code booking.create.request} (PP-04, contract §8.5): the single shared shape, payment fields at the top. */
    public record CreateBookingRequest(String orderId, String quoteId, String quoteRequestId, String customerId,
                                       String customerName, String customerEmail, String platformId,
                                       String providerId, String branchId, String roomId, String membership,
                                       LocalDate checkIn, LocalDate checkOut, int quantity, int adults, int children,
                                       Money totalAmount, String paymentProvider, String cpPaymentId,
                                       String paymentStatus, String captureReference, String merchantReference,
                                       Money baseAmount, Money gatewayAmount, String fxQuoteId, BigDecimal fxRate,
                                       Instant paidAt, String idempotencyKey) {
    }

    /** {@code booking.lookup.request} (PP-06b): reconciliation of one order only. */
    public record LookupRequest(String platformId, String customerId, String orderId) {
    }

    /**
     * A reservation snapshot: the PP-04 accepted reply, a PP-06b {@code BookingSummary} or a CP-01 payload. PP-04 and
     * PP-06b name the status {@code bookingStatus}, CP-01 names it {@code status}.
     */
    public record Snapshot(String bookingId, String orderId, String customerId, String platformId,
                           String providerId, String providerName, String branchId, String roomName,
                           Long reservationVersion, String status, String bookingStatus, Instant reviewEligibleFrom,
                           String reviewEligibilityStatus, String propertyTimeZone, Instant updatedAt) {

        public String reservationStatus() {
            return status != null ? status : bookingStatus;
        }
    }

    /** {@code booking.create.response} data, and {@code booking.lookup.response} data (with {@code booking}). */
    public record OrderDecision(String orderId, String orderDecision, String bookingId, String platformId,
                                String providerId, String branchId, String bookingStatus, Long reservationVersion,
                                Instant reviewEligibleFrom, String reviewEligibilityStatus, String propertyTimeZone,
                                Snapshot booking, DecisionError error) {
    }

    public record DecisionError(String code, String message, Boolean retryable) {
    }
}
