package vn.rmit.roomscanner.cp.booking.service;

import java.net.URI;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;

/** Calls {@code POST /internal/v1/booking-payments} on Payment Service (M2-19). */
@Component
public class RestPaymentCheckouts implements PaymentCheckouts {

    static final String PATH = "/internal/v1/booking-payments";
    private static final Set<String> OPEN_STATUSES = Set.of("PAYER_ACTION_REQUIRED", "PAYMENT_PENDING");
    /** 409 codes that mean "no money for this attempt": the order may be closed. */
    private static final Set<String> CLOSED_CONFLICTS = Set.of("QUOTE_EXPIRED", "PAYMENT_ATTEMPT_CLOSED");

    private final RestClient payments;
    private final ObjectMapper json;

    public RestPaymentCheckouts(RestClient paymentRestClient, ObjectMapper json) {
        this.payments = paymentRestClient;
        this.json = json;
    }

    @Override
    public Checkout start(CheckoutRequest request) {
        Checkout checkout;
        try {
            checkout = payments.post().uri(PATH).contentType(MediaType.APPLICATION_JSON).body(request).retrieve()
                    .body(Checkout.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().is5xxServerError()) {
                throw new PaymentUnavailable("Payment Service answered " + response.getStatusCode().value(), response);
            }
            throw refusal(response.getStatusCode().value(), response.getResponseBodyAsString());
        } catch (ResourceAccessException unreachable) {
            throw new PaymentUnavailable("Payment Service is unreachable", unreachable);
        } catch (RestClientException unreadable) {
            // Payment may have created the attempt; the same attemptKey returns it on the next try.
            throw new PaymentUnavailable("Payment Service sent a reply Booking cannot read", unreadable);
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
    private RuntimeException refusal(int status, String body) {
        String code = null;
        String message = "Checkout couldn't be started for this order.";
        try {
            JsonNode error = json.readTree(body).path("error");
            code = error.path("code").asText(null);
            message = error.path("message").asText(message);
        } catch (Exception unreadable) {
            // handled below
        }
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
