package vn.rmit.roomscanner.cp.booking.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

/** REST shapes for HTTP-18, HTTP-19 and the hold release (frontend → CP). */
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
                               Integer quantity, Integer adults, Integer children) {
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
