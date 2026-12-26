package vn.rmit.roomscanner.cp.payment.psp;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;

/**
 * The internal PSP port of contract §5 "External PSP adapter contract". M2-19 implements the pay-now operations
 * ({@code createCheckout}, {@code captureOrPayNow}, {@code query}, {@code verifyCallback}). Refund, authorize,
 * release and payout join with M2-30, M2-40 and M2-49.
 *
 * <p>Every call either returns a definitive answer from the PSP or throws {@link PspUnavailable}. A timeout is
 * never turned into a success or a failure.
 */
public interface PspAdapter {

    /** Public provider code, for example {@code PAYPAL}. */
    String provider();

    /** True when the server has the credentials this adapter needs. */
    boolean configured();

    /**
     * Opens a hosted checkout. The same {@code paymentId} always opens the same PSP order.
     *
     * @throws PspRejected    the PSP refused the order; no checkout exists
     * @throws PspUnavailable no definitive answer; retry with the same {@code paymentId}
     */
    CheckoutSession createCheckout(CheckoutCommand command);

    /**
     * Captures an approved order. Retrying with the same {@code requestId} never captures twice.
     *
     * @param sendBefore the POST is sent only if this instant has not passed once the adapter is ready to send
     *                   (after any OAuth refresh)
     * @throws CaptureDeadlinePassed the deadline passed first; nothing was sent by this call
     */
    CaptureResult capture(String orderReference, String requestId, Instant sendBefore);

    /**
     * Reads the order and any capture on it, without capturing. Used after the hold ended, when CP may only verify
     * a charge that already happened. {@code NOT_APPROVED} means the order has no capture.
     */
    CaptureResult queryOrder(String orderReference);

    /** Reads a capture the PSP already created (settles {@code PAYMENT_PENDING}). */
    CaptureResult queryCapture(String captureReference);

    /**
     * Reads a capture and checks with the PSP that it belongs to {@code orderReference}. Used for a verified
     * webhook that reports a charge on an attempt CP already closed (M2-31, contract §8.4): only the PSP's own
     * record of the capture may reopen such an attempt, never the webhook body.
     *
     * @throws PspUnavailable no definitive answer, or the PSP shows the capture under another order; the caller
     *                        keeps the webhook retryable. A PSP without this check is always unavailable.
     */
    default CaptureResult queryCaptureOfOrder(String orderReference, String captureReference) {
        throw new PspUnavailable(provider() + " cannot check which order a capture belongs to", null);
    }

    /**
     * Refunds a completed capture in full (M2-30, contract §8.6). Retrying with the same {@code requestId} returns the
     * first refund and never refunds twice.
     *
     * @throws PspUnavailable no definitive answer; retry with the same {@code requestId}
     */
    RefundResult refund(String captureReference, String requestId, long amountMinor, String currency);

    /**
     * Checks a webhook delivery with the PSP.
     *
     * @param headers request headers with lower-case names
     * @param rawBody the body exactly as received
     * @throws PspUnavailable the PSP could not be asked, or webhooks are not configured
     */
    boolean verifyWebhook(Map<String, String> headers, String rawBody);

    record CheckoutCommand(UUID paymentId, PaymentPurpose purpose, UUID purposeRefId, long amountMinor,
                           String currency, URI returnUrl, URI cancelUrl) {
    }

    record CheckoutSession(String orderReference, URI checkoutUrl) {
    }

    /** What the PSP says about a capture. {@code UNRESOLVED} means the outcome is not known yet. */
    record CaptureResult(Kind kind, String captureReference, Long amountMinor, String currency, Instant capturedAt,
                         FailureCause cause) {

        public enum Kind { COMPLETED, PENDING, FAILED, NOT_APPROVED, UNRESOLVED }

        public static CaptureResult completed(String reference, long amountMinor, String currency, Instant at) {
            return new CaptureResult(Kind.COMPLETED, reference, amountMinor, currency, at, null);
        }

        public static CaptureResult pending(String reference) {
            return new CaptureResult(Kind.PENDING, reference, null, null, null, null);
        }

        public static CaptureResult failed(String reference, FailureCause cause) {
            return new CaptureResult(Kind.FAILED, reference, null, null, null, cause);
        }

        public static CaptureResult notApproved() {
            return new CaptureResult(Kind.NOT_APPROVED, null, null, null, null, null);
        }

        public static CaptureResult unresolved(String reference) {
            return new CaptureResult(Kind.UNRESOLVED, reference, null, null, null, null);
        }
    }

    /** What the PSP says about a refund. {@code PENDING} settles later; retry with the same request ID. */
    record RefundResult(Kind kind, String refundReference, String failureCode) {

        public enum Kind { COMPLETED, PENDING, FAILED }
    }

    /** No definitive answer: timeout, connection error, 5xx, throttling or an authentication problem on our side. */
    final class PspUnavailable extends RuntimeException {
        public PspUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The capture deadline passed before the POST could be sent. This call sent nothing. */
    final class CaptureDeadlinePassed extends RuntimeException {
        public CaptureDeadlinePassed() {
            super("capture deadline passed before dispatch");
        }
    }

    /** A definitive refusal; nothing was charged. */
    final class PspRejected extends RuntimeException {
        private final transient FailureCause failure;

        public PspRejected(FailureCause failure) {
            super(failure.code());
            this.failure = failure;
        }

        public FailureCause failure() {
            return failure;
        }
    }
}
