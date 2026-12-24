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
     * {@code platformCode}, {@code providerId} and {@code checkIn} let Payment choose escrow (M2-41); they are fixed
     * per order, so a retry sends the same values.
     */
    record CheckoutRequest(UUID orderId, UUID customerId, String attemptKey, String purpose, String paymentProvider,
                           Money amount, Instant payBy, String platformCode, String providerId,
                           java.time.LocalDate checkIn) {
    }

    record Checkout(UUID cpPaymentId, String paymentProvider, String paymentStatus, String checkoutUrl,
                    Instant expiresAt) {
    }

    /**
     * No usable answer: Payment could not be reached, timed out, failed, sent a reply Booking cannot use, or
     * reports an attempt state Booking cannot settle here. Payment may already hold the attempt, so the same
     * request (same {@code attemptKey}) is retried and nothing is stored.
     */
    final class PaymentUnavailable extends RuntimeException {
        public PaymentUnavailable(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** Payment definitively refused this attempt and took no money: the order can be closed. */
    final class PaymentRefused extends RuntimeException {
        private final int status;
        private final String code;

        public PaymentRefused(int status, String code, String message) {
            super(message);
            this.status = status;
            this.code = code;
        }

        public int status() {
            return status;
        }

        public String code() {
            return code;
        }
    }

    /**
     * @throws PaymentUnavailable on a connection failure, timeout, 5xx, an unusable reply or an open attempt
     * @throws PaymentRefused     for a definitive refusal ({@code 400}, {@code 422}, {@code 409 QUOTE_EXPIRED} or
     *                            {@code 409 PAYMENT_ATTEMPT_CLOSED})
     * @throws vn.rmit.roomscanner.cp.booking.domain.BookingException {@code 409 PAYMENT_ALREADY_SUCCEEDED}: the
     *                            order is paid, so it is neither closed nor stored as a failure
     */
    Checkout start(CheckoutRequest request);
}
