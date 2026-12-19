package vn.rmit.roomscanner.cp.booking.service;

import java.time.Instant;
import java.util.UUID;

import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;

/**
 * Starts the first payment attempt of an order in CP Payment Service (internal, not exposed by the Gateway).
 * Payment owns the PSP call; Booking only needs the attempt reference and the provider checkout URL for HTTP-19.
 */
public interface PaymentCheckouts {

    /**
     * {@code attemptKey} is stable for one order's first attempt, so a retried HTTP-19 never opens a second
     * checkout. {@code payBy} is the quote hold expiry: Payment must not start a checkout that ends later.
     */
    record CheckoutRequest(UUID orderId, UUID customerId, String attemptKey, String purpose, String paymentProvider,
                           Money amount, Instant payBy) {
    }

    record Checkout(UUID cpPaymentId, String paymentProvider, String paymentStatus, String checkoutUrl,
                    Instant expiresAt) {
    }

    /** Payment could not be reached or did not answer; the same request may be retried. */
    final class PaymentUnavailable extends RuntimeException {
        public PaymentUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /**
     * @throws PaymentUnavailable on a connection failure, timeout or 5xx response
     * @throws vn.rmit.roomscanner.cp.booking.domain.BookingException for a definitive refusal or invalid reply
     */
    Checkout start(CheckoutRequest request);
}
