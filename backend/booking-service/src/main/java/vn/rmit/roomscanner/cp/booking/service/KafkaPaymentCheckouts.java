package vn.rmit.roomscanner.cp.booking.service;

import java.net.URI;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;

/** CP-only Kafka payment.checkout request/reply. */
@Component
public class KafkaPaymentCheckouts implements PaymentCheckouts {

    private static final Set<String> OPEN_STATUSES = Set.of("PAYER_ACTION_REQUIRED", "PAYMENT_PENDING");
    /** 409 codes that mean "no money for this attempt": the order may be closed. */
    private static final Set<String> CLOSED_CONFLICTS = Set.of("QUOTE_EXPIRED", "PAYMENT_ATTEMPT_CLOSED");

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public KafkaPaymentCheckouts(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    @Override
    public Checkout start(CheckoutRequest request) {
        Checkout checkout;
        try {
            checkout = calls.call(InternalCalls.CHECKOUT, request.orderId().toString(), request)
                    .read(codec, Checkout.class);
        } catch (InternalCalls.Refusal e) {
            throw refusal(e.status, e.body);
        } catch (RuntimeException unavailable) {
            throw new PaymentUnavailable("Payment service unavailable", unavailable);
        }
        if (checkout == null || checkout.cpPaymentId() == null || checkout.paymentStatus() == null
                || !OPEN_STATUSES.contains(checkout.paymentStatus())
                || !request.paymentProvider().equals(checkout.paymentProvider()) || !secure(checkout.checkoutUrl())) {
            throw new PaymentUnavailable("Payment Service sent a checkout Booking cannot use", null);
        }
        return checkout;
    }

    /**
     * Sorts a 4xx by what it says about money. {@code 400}, {@code 422} and the closed-attempt {@code 409}s are
     * definitive refusals. A paid order is reported as such. Any other {@code 409} (an open attempt, a key
     * conflict) or an unreadable body leaves the attempt's state unknown, so it is retried, never stored.
     */
    private RuntimeException refusal(int status, JsonNode body) {
        JsonNode error = body.path("error");
        String code = error.path("code").asText(null);
        String message = error.path("message").asText("Checkout couldn't be started for this order.");
        if (code == null || code.isBlank()) {
            return new PaymentUnavailable("Payment Service answered " + status + " without an error code", null);
        }
        if (status == 409 && "PAYMENT_ALREADY_SUCCEEDED".equals(code)) {
            return new BookingException(HttpStatus.CONFLICT, code, "This booking is already paid. Check My bookings.");
        }
        if (status == 400 || status == 422 || (status == 409 && CLOSED_CONFLICTS.contains(code))) {
            return new PaymentRefused(status == 409 ? 409 : 422, code, message);
        }
        return new PaymentUnavailable("Payment Service answered " + status + " " + code, null);
    }

    private static boolean secure(String url) {
        try {
            URI uri = URI.create(url);
            return "https".equals(uri.getScheme()) && uri.getHost() != null;
        } catch (RuntimeException invalid) {
            return false;
        }
    }
}
