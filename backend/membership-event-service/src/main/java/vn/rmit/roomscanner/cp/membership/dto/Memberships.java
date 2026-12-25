package vn.rmit.roomscanner.cp.membership.dto;

import java.time.Instant;
import java.util.UUID;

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

    public record ApiError(String code, String message, boolean retryable) {
    }

    public record ErrorEnvelope(ApiError error) {
    }
}
