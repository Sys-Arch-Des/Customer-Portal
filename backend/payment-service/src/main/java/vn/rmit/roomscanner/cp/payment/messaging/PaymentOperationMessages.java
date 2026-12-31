package vn.rmit.roomscanner.cp.payment.messaging;

import java.time.Instant;

/**
 * Wire payloads of PP-09 {@code payment.operation.acknowledged} and CP-05 {@code payment.operation.result}
 * (contract §8.8). A nullable field is sent as {@code null} (PP contract §1.2).
 */
public final class PaymentOperationMessages {

    private PaymentOperationMessages() {
    }

    /** {@code data} of the PP-09 reply on {@code rs.pp.payment.command.response}. */
    public record Acknowledgement(String operationId, String idempotencyKey, String status,
                                  String providerOperationReference, String failureCode) {
    }

    /**
     * CP-05 on {@code rs.pp.payment.command.result}, keyed by {@code operationId}. {@code amount} is in minor units
     * of {@code currency}, as listed field by field in §8.8. {@code providerOperationReference} is {@code null}
     * when CP decided without a PSP call; its meaning follows {@code operation} (refund ID for REFUND, payout item
     * ID for RETURN_PAYOUT), so references of different operations never overwrite one another.
     */
    public record Result(String operationId, String idempotencyKey, String orderId, String bookingId,
                         String cpPaymentId, String paymentProvider, String operation, String sourceAccountOwner,
                         String providerId, String providerOperationReference, long amount, String currency,
                         String status, String failureCode, Instant completedAt) {
    }
}
