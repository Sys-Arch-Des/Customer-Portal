package vn.rmit.roomscanner.cp.membership.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

//REST shapes of the membership API (contract §5).
public final class Memberships {
    private Memberships() {
    }

    public record Envelope<T>(T data) {
    }

    // ISO 4217 currency with an integer amount in minor units (contract §1.4 {@code Money}).
    public record Money(long amount, String currency) {
    }

    // HTTP-09 {@code data}. A Standard customer has no start, end or paid amount.
    public record MembershipView(UUID customerId, String membership, String status, Instant startsAt,
                                 Instant premiumUntil, Money amountPaid) {
    }

    // HTTP-10 body. The price is CP's own and is never read from the client.
    public record PurchaseRequest(String paymentProvider) {
    }

    // HTTP-10 {@code data}. {@code membership} stays STANDARD until the payment is verified.
    public record PurchaseView(UUID purchaseId, UUID paymentId, String membership, String paymentProvider,
                               String paymentStatus, Money baseAmount, Money gatewayAmount, Object fxQuote,
                               String checkoutUrl, Instant expiresAt) {
    }

    // fieldErrors is left out when it is empty.
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record ApiError(String code, String message, boolean retryable, List<FieldError> fieldErrors) {
    }

    public record FieldError(String field, String message) {
    }

    public record ErrorEnvelope(ApiError error) {
    }
}
