package vn.rmit.roomscanner.cp.booking.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/** REST shapes for HTTP-18, HTTP-19, HTTP-22 and the hold release (frontend → CP). */
public final class Bookings {
    private Bookings() {
    }

    /** ISO 4217 currency with an integer amount in minor units (contract §1.4 {@code Money}). */
    public record Money(long amount, String currency) {
    }

    /**
     * HTTP-18 request. {@code quoteRequestId} is optional: send the same one again to retry a request whose
     * outcome was not confirmed; omit it to start a new quote.
     */
    public record QuoteRequest(UUID quoteRequestId, String roomId, LocalDate checkIn, LocalDate checkOut,
                               Integer quantity, Integer adults, Integer children, String platformId) {
        public QuoteRequest(UUID id, String room, LocalDate in, LocalDate out, Integer rooms, Integer adults,
                            Integer children) {
            this(id, room, in, out, rooms, adults, children, null);
        }
    }

    public record Quote(String quoteId, UUID quoteRequestId, String roomId, String providerId, LocalDate checkIn,
                        LocalDate checkOut, int quantity, int adults, int children, String membership,
                        String discountPackageId, Money subtotalAmount, Money discountAmount, Money totalAmount,
                        Instant expiresAt, String holdStatus) {
    }

    public record HoldRelease(String quoteId, String holdStatus) {
    }

    /** HTTP-19 request (contract §8.4). */
    public record CreateOrder(String quoteId, UUID quoteRequestId, String paymentProvider) {
    }

    /** HTTP-19 {@code 202 Accepted} body (contract §8.4). */
    public record OrderCheckout(UUID orderId, UUID cpPaymentId, String quoteId, String paymentProvider,
                                String orderStatus, String paymentStatus, String checkoutUrl, Instant expiresAt) {
    }

    /** HTTP-22 request body (optional). {@code reason} is shown to the property, at most 500 characters. */
    public record CancellationRequest(String reason) {
    }

    /**
     * HTTP-22 {@code 202 Accepted} body. {@code cancellationStatus} is {@code REQUESTED} until PP decides;
     * {@code reservationStatus} is PP's status, still {@code PENDING} or {@code APPROVED} at this point.
     */
    public record CancellationAccepted(String bookingId, UUID cancellationId, String cancellationStatus,
                                       String reservationStatus) {
    }

    public record Envelope<T>(T data) {
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record ApiError(String code, String message, boolean retryable, List<FieldError> fieldErrors) {
    }

    public record FieldError(String field, String message) {
    }

    public record ErrorEnvelope(ApiError error) {
    }
}
