package vn.rmit.roomscanner.cp.payment.psp;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import vn.rmit.roomscanner.cp.payment.domain.FailureCause;
import vn.rmit.roomscanner.cp.payment.domain.PaymentPurpose;

/**
 * The internal PSP port of contract §5 "External PSP adapter contract". M2-19 implements the pay-now operations
 * ({@code createCheckout}, {@code captureOrPayNow}, {@code query}, {@code verifyCallback}). Refund joined with
 * M2-30, the provider-funded return payout with M2-40, and authorize, capture of an authorization and void with
 * M2-41 (escrow). Release to the provider joins with the release card.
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
     * Refunds a completed capture, in full for M2-30 (contract §8.6) and in full or in part for a PP-09
     * {@code REFUND} (M2-40, §8.8). Retrying with the same {@code requestId} returns the
     * first refund and never refunds twice.
     *
     * @throws PspUnavailable no definitive answer; retry with the same {@code requestId}
     */
    RefundResult refund(String captureReference, String requestId, long amountMinor, String currency);

    /**
     * The PSP's payer ID of an order (PayPal {@code payer.payer_id} of {@code GET /v2/checkout/orders/{id}}), or
     * {@code null} when the order has none. Used for a payment captured before M2-40 stored the payer.
     *
     * @throws PspUnavailable no definitive answer
     */
    String payerOf(String orderReference);

    /**
     * Sends one payout from a provider's own PSP account (M2-40 {@code RETURN_PAYOUT}, contract §8.8) to a payer ID.
     * {@code requestId} is both PayPal's {@code sender_batch_id} and its {@code PayPal-Request-Id}, so a retry
     * never pays twice: PayPal replays the first batch or refuses the duplicate with a link to it.
     *
     * @param source the provider app's client credentials; a token is fetched for that app only
     * @throws SourceUnavailable no token for the source account, so nothing was sent; retry later
     * @throws PspUnavailable    the request was sent but no definitive answer came back; reconcile with the same ID
     */
    /**
     * Gets (or reuses) the source account's token before CP records that a payout POST may follow, so a token
     * failure is known to have sent nothing.
     *
     * @throws SourceUnavailable no token for that account
     */
    default void prepareSource(SourceCredentials source) {
    }

    PayoutResult payout(SourceCredentials source, String requestId, String receiverPayerId, long amountMinor,
                        String currency, String note);

    /** Reads a payout batch created by {@link #payout} ({@code GET /v1/payments/payouts/{batchId}}). */
    PayoutResult queryPayout(SourceCredentials source, String batchReference);

    interface MerchantPayouts {
        String releaseBody(String operation, String type, String receiver, long amount, String currency);
        PayoutResult release(String operation, String body, String batch, boolean cancelling);
    }

    /** A provider's PSP app credentials, read from CP's secret store. Never logged. */
    record SourceCredentials(String clientId, String clientSecret) {
        @Override
        public String toString() {
            return "SourceCredentials[<redacted>]";
        }
    }

    /**
     * What the PSP says about a payout. {@code batchReference} is the PSP batch ID, {@code itemReference} the item
     * ID once the PSP has one. {@code PENDING} settles later with {@link #queryPayout}. {@code NOT_PERMITTED}: the PSP
     * refused the source app itself (no Payouts permission), so this request created no batch.
     */
    record PayoutResult(Kind kind, String batchReference, String itemReference, String failureCode) {

        public enum Kind { SUCCEEDED, PENDING, FAILED, NOT_PERMITTED }
    }

    /** The source account's credentials were refused or no token came back: nothing was sent. */
    final class SourceUnavailable extends RuntimeException {
        public SourceUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * Checks a webhook delivery with the PSP.
     *
     * @param headers request headers with lower-case names
     * @param rawBody the body exactly as received
     * @throws PspUnavailable the PSP could not be asked, or webhooks are not configured
     */
    boolean verifyWebhook(Map<String, String> headers, String rawBody);

    /** {@code authorize}: open the order with {@code intent=AUTHORIZE} (escrow, M2-41) instead of {@code CAPTURE}. */
    record CheckoutCommand(UUID paymentId, PaymentPurpose purpose, UUID purposeRefId, long amountMinor,
                           String currency, URI returnUrl, URI cancelUrl, boolean authorize) {
    }

    // ------------------------------------------------------------------ escrow (M2-41)

    /**
     * Authorizes an approved {@code intent=AUTHORIZE} order. Retrying with the same {@code requestId} returns the first
     * authorization and never authorizes twice.
     *
     * @param sendBefore the POST is sent only if this instant has not passed once the adapter is ready to send
     * @throws CaptureDeadlinePassed the deadline passed first; nothing was sent by this call
     * @throws PspUnavailable        no definitive answer; retry with the same {@code requestId}
     */
    default AuthorizationResult authorize(String orderReference, String requestId, Instant sendBefore) {
        throw new PspUnavailable(provider() + " cannot authorize", null);
    }

    /**
     * Captures an authorization in full ({@code final_capture}). Retrying with the same {@code requestId} never
     * captures twice. {@code orderReference} is read when the PSP says the authorization was captured already.
     *
     * @throws CaptureDeadlinePassed the deadline passed first; nothing was sent by this call
     */
    default CaptureResult captureAuthorization(String orderReference, String authorizationReference,
                                               String requestId, long amountMinor, String currency,
                                               Instant sendBefore) {
        throw new PspUnavailable(provider() + " cannot capture an authorization", null);
    }

    /**
     * Voids an authorization that was not captured, so no money can move. {@code CAPTURED} means the PSP refused
     * because the authorization was captured already.
     *
     * @throws PspUnavailable no definitive answer; retry with the same {@code requestId}
     */
    default VoidResult voidAuthorization(String authorizationReference, String requestId) {
        throw new PspUnavailable(provider() + " cannot void", null);
    }

    /** Reads an authorization ({@code GET /v2/payments/authorizations/{id}}). */
    default AuthorizationResult queryAuthorization(String authorizationReference) {
        throw new PspUnavailable(provider() + " cannot read authorizations", null);
    }

    /** The order's authorization, if the PSP shows one ({@code NOT_APPROVED} when it has none). */
    default AuthorizationResult findAuthorization(String orderReference) {
        throw new PspUnavailable(provider() + " cannot read authorizations", null);
    }

    /**
     * What the PSP says about an authorization. {@code AUTHORIZED}: it can be captured. {@code PENDING}: not yet.
     * {@code CAPTURED}: it was captured (read the order for the capture). {@code CLOSED}: voided or expired, nothing can
     * be captured. {@code FAILED}: denied or refused, nothing was authorized. {@code NOT_APPROVED}: the buyer has not
     * approved yet, or the order has no authorization.
     */
    record AuthorizationResult(Kind kind, String authorizationReference, FailureCause cause, String payerReference) {

        public enum Kind { AUTHORIZED, PENDING, CAPTURED, CLOSED, FAILED, NOT_APPROVED }

        public static AuthorizationResult of(Kind kind, String reference) {
            return new AuthorizationResult(kind, reference, null, null);
        }
    }

    /** {@code VOIDED}: no money can move (voided now, earlier, or expired). {@code CAPTURED}: too late to void. */
    record VoidResult(Kind kind) {

        public enum Kind { VOIDED, CAPTURED }
    }

    record CheckoutSession(String orderReference, URI checkoutUrl) {
    }

    /** What the PSP says about a capture. {@code UNRESOLVED} means the outcome is not known yet. */
    record CaptureResult(Kind kind, String captureReference, Long amountMinor, String currency, Instant capturedAt,
                         FailureCause cause, String payerReference) {

        public enum Kind { COMPLETED, PENDING, FAILED, NOT_APPROVED, UNRESOLVED }

        /** The same answer with the PSP's payer ID (PayPal {@code payer.payer_id}), kept for RETURN_PAYOUT (M2-40). */
        public CaptureResult withPayer(String payer) {
            return new CaptureResult(kind, captureReference, amountMinor, currency, capturedAt, cause, payer);
        }

        public static CaptureResult completed(String reference, long amountMinor, String currency, Instant at) {
            return new CaptureResult(Kind.COMPLETED, reference, amountMinor, currency, at, null, null);
        }

        public static CaptureResult pending(String reference) {
            return new CaptureResult(Kind.PENDING, reference, null, null, null, null, null);
        }

        public static CaptureResult failed(String reference, FailureCause cause) {
            return new CaptureResult(Kind.FAILED, reference, null, null, null, cause, null);
        }

        public static CaptureResult notApproved() {
            return new CaptureResult(Kind.NOT_APPROVED, null, null, null, null, null, null);
        }

        public static CaptureResult unresolved(String reference) {
            return new CaptureResult(Kind.UNRESOLVED, reference, null, null, null, null, null);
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
