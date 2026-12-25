package vn.rmit.roomscanner.cp.membership.service;

import java.time.Instant;
import java.util.UUID;

import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;

//Payment Service as the purchase flow sees it. */
public interface PaymentCheckouts{
    //Payload of {@code payment.checkout.request}. The same {@code attemptKey} and fields return the same checkout. */
    record CheckoutRequest(String purpose, UUID purposeRefId, UUID customerId, String attemptKey,
                           String paymentProvider, Money amount, Instant payBy) {
    }

    //Data of {@code payment.checkout.response}. */
    record Checkout(UUID cpPaymentId, String paymentProvider, String paymentStatus, String checkoutUrl,
                    Instant expiresAt) {
    }

    //Payment's definitive answer that this attempt has no checkout. */
    class CheckoutRefused extends RuntimeException {

        private final String code;

        public CheckoutRefused(String code, String message) {
            super(message);
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    /* Opens the checkout, or returns the one the same request opened before.
     * @throws CheckoutRefused when Payment refused it for good
     * @throws vn.rmit.roomscanner.cp.membership.domain.MembershipException 503 when the outcome is unknown; asking
     *         again with the same request is safe
     */
    Checkout open(CheckoutRequest request);
}