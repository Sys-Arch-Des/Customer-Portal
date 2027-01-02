package vn.rmit.roomscanner.cp.booking.service;

import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;

/** Payment's {@code POST /internal/v1/booking-payments/{paymentId}/refunds} (M2-30, contract §8.6). */
@Component
public class PaymentRefunds {

    public enum Outcome { PENDING, SUCCEEDED, FAILED }

    /** Payment's answer; {@code PENDING} also covers no answer at all, so the same operation is asked again. */
    public record RefundOutcome(Outcome outcome, String reference, String failureCode) {
    }

    record RefundRequest(String operationId, UUID orderId, Money amount, String reasonCode) {
    }

    private final RestClient payments;
    private final ObjectMapper json;

    public PaymentRefunds(@Qualifier("paymentRestClient") RestClient payments, ObjectMapper json) {
        this.payments = payments;
        this.json = json;
    }

    public RefundOutcome refund(UUID paymentId, String operationId, UUID orderId, Money amount) {
        return refund(paymentId, operationId, orderId, amount, "BOOKING_REJECTED");
    }

    RefundOutcome refund(UUID paymentId, String operationId, UUID orderId, Money amount, String reason) {
        JsonNode reply;
        try {
            reply = payments.post().uri("/internal/v1/booking-payments/{paymentId}/refunds", paymentId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(new RefundRequest(operationId, orderId, amount, reason))
                    .retrieve().body(JsonNode.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().is5xxServerError()) {
                return new RefundOutcome(Outcome.PENDING, null, "PAYMENT_HTTP_" + response.getStatusCode().value());
            }
            // 404/409/422: Booking asked for something Payment will never do. Keep it visible, do not loop.
            String code = "PAYMENT_HTTP_" + response.getStatusCode().value();
            try {
                code = json.readTree(response.getResponseBodyAsString()).path("error").path("code").asText(code);
            } catch (Exception unreadable) {
                // keep the HTTP status
            }
            return new RefundOutcome(Outcome.FAILED, null, code);
        } catch (RestClientException | IllegalArgumentException | IllegalStateException unreachable) {
            return new RefundOutcome(Outcome.PENDING, null, "PAYMENT_UNREACHABLE");
        }
        if (reply == null) {
            return new RefundOutcome(Outcome.PENDING, null, "PAYMENT_EMPTY_REPLY");
        }
        Outcome outcome = switch (reply.path("status").asText("")) {
            case "SUCCEEDED" -> Outcome.SUCCEEDED;
            case "FAILED" -> Outcome.FAILED;
            default -> Outcome.PENDING;
        };
        return new RefundOutcome(outcome, reply.path("refundReference").asText(null),
                reply.path("failureCode").asText(null));
    }
}
