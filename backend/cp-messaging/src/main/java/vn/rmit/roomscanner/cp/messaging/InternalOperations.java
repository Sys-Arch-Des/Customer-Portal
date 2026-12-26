package vn.rmit.roomscanner.cp.messaging;

/* Request/reply operations between CP services (BE-U02). They are not part of the CP ↔ PP index in
 * {@link KafkaOperations}, and PP has no access to their topics.
 */
public final class InternalOperations {

    /** Topic constant for {@code @KafkaListener}, which needs a compile-time value. */
    public static final String PAYMENT_CHECKOUT_REQUEST_TOPIC = "rs.cp.payment.checkout.request";

    /** Membership (M2-35) and Booking (M2-70) → Payment: open a PayPal checkout. The record key is purposeRefId. */
    public static final KafkaOperation PAYMENT_CHECKOUT = new KafkaOperation("CP-INT-CHECKOUT",
            PAYMENT_CHECKOUT_REQUEST_TOPIC, "payment.checkout.request",
            "rs.cp.payment.checkout.response", "payment.checkout.response");

    private InternalOperations() {
    }
}