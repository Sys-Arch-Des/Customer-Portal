package vn.rmit.roomscanner.cp.payment.domain;

import java.util.Map;

/**
 * The exact reason an attempt failed, as a stable code plus a message that is safe to show the customer
 * (ERD {@code failure_code}, {@code failure_message}). PayPal issue codes keep their own name so the cause is
 * never blurred into a generic error. Raw PayPal text is never shown.
 */
public record FailureCause(String code, String message) {

    public static final FailureCause PAYER_CANCELLED = new FailureCause("PAYER_CANCELLED",
            "You cancelled the payment on PayPal. No money was taken.");
    public static final FailureCause CHECKOUT_EXPIRED = new FailureCause("CHECKOUT_EXPIRED",
            "The room hold ended before the payment was completed. No money was taken.");
    public static final FailureCause CAPTURE_DECLINED = new FailureCause("CAPTURE_DECLINED",
            "PayPal declined the payment. No money was taken.");
    public static final FailureCause CAPTURE_FAILED = new FailureCause("CAPTURE_FAILED",
            "PayPal could not complete the payment. No money was taken.");
    public static final FailureCause HOLD_ENDED_BEFORE_CAPTURE = new FailureCause("HOLD_ENDED_BEFORE_CAPTURE",
            "The room hold ended before PayPal confirmed the payment. We are checking it with PayPal.");
    /** M2-41: the hold ended after PayPal authorized the payment, so CP voided the authorization. */
    public static final FailureCause HOLD_ENDED_AUTHORIZATION_VOIDED = new FailureCause(
            "HOLD_ENDED_AUTHORIZATION_VOIDED",
            "The room hold ended before the payment was completed. PayPal released the authorization; no money was "
                    + "taken.");
    public static final FailureCause AUTHORIZATION_DENIED = new FailureCause("AUTHORIZATION_DENIED",
            "PayPal did not authorize the payment. No money was taken.");
    public static final FailureCause AMOUNT_MISMATCH = new FailureCause("AMOUNT_MISMATCH",
            "PayPal reported a different amount. We are checking this payment.");

    private static final Map<String, String> PAYPAL_ISSUES = Map.of(
            "INSTRUMENT_DECLINED", "PayPal declined the selected card or account. Try again with another one.",
            "PAYER_CANNOT_PAY", "PayPal could not take this payment from your account. Try another payment method.",
            "TRANSACTION_REFUSED", "PayPal refused the transaction. No money was taken.",
            "PAYER_ACCOUNT_RESTRICTED", "Your PayPal account is restricted. Contact PayPal or use another account.",
            "PAYER_ACCOUNT_LOCKED_OR_CLOSED", "Your PayPal account is locked or closed. Use another account.",
            "MAX_NUMBER_OF_PAYMENT_ATTEMPTS_EXCEEDED", "Too many payment attempts on PayPal. Start a new payment.",
            "ORDER_EXPIRED", "The PayPal checkout expired. No money was taken.");

    /** A PayPal {@code details[].issue} or capture {@code status_details.reason}, kept by name. */
    public static FailureCause paypal(String issue) {
        if (issue == null || issue.isBlank()) {
            return CAPTURE_FAILED;
        }
        String code = issue.length() > 60 ? issue.substring(0, 60) : issue;
        return new FailureCause(code, PAYPAL_ISSUES.getOrDefault(code,
                "PayPal could not complete the payment (" + code + "). No money was taken."));
    }
}
