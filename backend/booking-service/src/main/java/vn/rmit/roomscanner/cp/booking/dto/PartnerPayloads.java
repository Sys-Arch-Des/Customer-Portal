package vn.rmit.roomscanner.cp.booking.dto;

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
                             String inventoryHoldStatus) {
    }

    /** {@code booking.quote.release.request}. */
    public record ReleaseRequest(String quoteId, String quoteRequestId, String customerId, String reasonCode,
                                 String idempotencyKey) {
    }

    /** {@code booking.quote.release.response} data: {@code HELD|CONVERTED|EXPIRED|RELEASED}. */
    public record ReleaseReply(String quoteId, String holdStatus) {
    }
}
