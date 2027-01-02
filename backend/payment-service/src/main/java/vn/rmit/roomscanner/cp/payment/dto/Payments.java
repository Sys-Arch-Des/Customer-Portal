package vn.rmit.roomscanner.cp.payment.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonInclude;

import vn.rmit.roomscanner.cp.payment.psp.AdapterRegistry;

/** REST shapes of HTTP-28, HTTP-29 and the internal Booking call. */
public final class Payments {
    private Payments() {
    }

    /** ISO 4217 currency with an integer amount in minor units (contract §1.4 {@code Money}). */
    public record Money(Long amount, String currency) {
    }

    /**
     * Booking → Payment: open the first PayPal attempt of an order (booking-service README). {@code platformCode},
     * {@code providerId} and {@code checkIn} choose between pay-now and escrow (M2-41); without them the attempt is
     * pay-now. They are not part of the request hash (see the payment README, "Escrow capture").
     */
    public record BookingPaymentRequest(UUID orderId, UUID customerId, String attemptKey, String purpose,
                                        String paymentProvider, Money amount, Instant payBy, String platformCode,
                                        String providerId, java.time.LocalDate checkIn) {

        public BookingPaymentRequest(UUID orderId, UUID customerId, String attemptKey, String purpose,
                                     String paymentProvider, Money amount, Instant payBy) {
            this(orderId, customerId, attemptKey, purpose, paymentProvider, amount, payBy, null, null, null);
        }
    }

    /* {@code payment.checkout.request} over Kafka: open a checkout for {@code purposeRefId}, the order ID of a BOOKING
     * or the purchase ID of a MEMBERSHIP. The same {@code attemptKey} and fields always return the same attempt.
     */
    public record CheckoutRequest(String purpose, UUID purposeRefId, UUID customerId, String attemptKey,
                                  String paymentProvider, Money amount, Instant payBy) {
    }

    /** Reply to Booking, unwrapped: Booking reads these fields at the top level. */
    public record Checkout(UUID cpPaymentId, String paymentProvider, String paymentStatus, String checkoutUrl,
                           Instant expiresAt) {
    }

    /**
     * HTTP-28 {@code data}. {@code unavailableReason} is {@code AMOUNT_BELOW_MINIMUM} or
     * {@code CURRENCY_NOT_SUPPORTED} when {@code items} is empty for that reason, otherwise null.
     */
    public record ProviderList(List<AdapterRegistry.Option> items, String unavailableReason) {
    }

    /**
     * HTTP-29 {@code data}. {@code failureCode} and {@code failureMessage} give the exact cause of a failed or
     * expired attempt; {@code checkoutUrl} is present only while PayPal waits for the buyer. {@code gatewayAmount}
     * is what PayPal charges, also before the capture; {@code fxQuote} is the rate locked for this attempt, or null
     * when nothing is converted (D28).
     */
    public record PaymentView(UUID paymentId, String businessType, UUID businessId, String provider, String status,
                              Money baseAmount, Money gatewayAmount, Instant authorizedAt, Instant capturedAt,
                              String failureCode, String failureMessage, String checkoutUrl, Instant expiresAt,
                              FxQuote fxQuote) {
    }

    /**
     * {@code rate} units of {@code baseCurrency} per 1 {@code gatewayCurrency}. {@code source} is {@code PAYPAL},
     * {@code VIETCOMBANK} or {@code FIXED}; {@code fxQuoteId} is PayPal's {@code fx_id}, null for the other sources.
     */
    public record FxQuote(String baseCurrency, String gatewayCurrency, BigDecimal rate, String source,
                          String fxQuoteId) {
    }

    /**
     * Public display rate (D28 §4.5): an estimate for showing a price in the other currency. It is never charged;
     * a checkout locks its own rate.
     */
    public record ExchangeRate(String baseCurrency, String currency, BigDecimal rate, String source,
                               Instant expiresAt) {
    }

    /** Booking's refund request after a definitive PP-04 rejection (M2-30). */
    public record RefundRequest(String operationId, UUID orderId, Money amount, String reasonCode) {
    }

    /** {@code status}: {@code PENDING} (ask again with the same operationId), {@code SUCCEEDED} or {@code FAILED}. */
    public record Refund(String operationId, UUID paymentId, String status, String refundReference,
                         String failureCode) {
    }

    /** HTTP-30 body. Optional: the order's provider is used when it is missing (PayPal only, D4). */
    public record AttemptRequest(String paymentProvider) {
    }

    /** HTTP-30 reply, the HTTP-19 shape (contract §8.4) with the new attempt's {@code cpPaymentId}. */
    public record AttemptStarted(UUID orderId, UUID cpPaymentId, String quoteId, String paymentProvider,
                                 String orderStatus, String paymentStatus, String checkoutUrl, Instant expiresAt) {
    }

    public record Envelope<T>(T data) {
    }

    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record ApiError(String code, String message, boolean retryable, List<FieldError> fieldErrors) {
    }

    public record FieldError(String field, String message) {
    }

    public record ErrorEnvelope(ApiError error) {
    }
}
