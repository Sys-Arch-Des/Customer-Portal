package vn.rmit.roomscanner.cp.booking.service;

import java.net.URI;
import java.util.Set;

import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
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
            throw refusal(response.getStatusCode(), response.getResponseBodyAsString());
        } catch (ResourceAccessException unreachable) {
            throw new PaymentUnavailable("Payment Service is unreachable", unreachable);
        } catch (RestClientException unreadable) {
            throw new BookingException(HttpStatus.BAD_GATEWAY, "INVALID_PAYMENT_RESPONSE",
                    "Checkout couldn't be started. Try again.");
        }
        if (checkout == null || checkout.cpPaymentId() == null || checkout.paymentStatus() == null
                || !OPEN_STATUSES.contains(checkout.paymentStatus())
                || !request.paymentProvider().equals(checkout.paymentProvider()) || !secure(checkout.checkoutUrl())) {
            throw new BookingException(HttpStatus.BAD_GATEWAY, "INVALID_PAYMENT_RESPONSE",
                    "Checkout couldn't be started. Try again.");
        }
        return checkout;
    }

    /** A definitive 4xx from Payment keeps its code; the status is normalised to what HTTP-19 may return. */
    private BookingException refusal(HttpStatusCode status, String body) {
        String code = "PAYMENT_REJECTED";
        String message = "Checkout couldn't be started for this order.";
        try {
            JsonNode error = json.readTree(body).path("error");
            code = error.path("code").asText(code);
            message = error.path("message").asText(message);
        } catch (Exception unreadable) {
            // keep the defaults
        }
        HttpStatus mapped = status.value() == 409 ? HttpStatus.CONFLICT : HttpStatus.UNPROCESSABLE_ENTITY;
        return new BookingException(mapped, code, message);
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
