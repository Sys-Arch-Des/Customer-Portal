package vn.rmit.roomscanner.cp.booking.service;

import java.util.Map;
import java.util.UUID;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;

/** CP-only Kafka payment.refund request/reply. */
@Component
public class PaymentRefunds {

    public enum Outcome { PENDING, SUCCEEDED, FAILED }

    /** Payment's answer; {@code PENDING} also covers no answer at all, so the same operation is asked again. */
    public record RefundOutcome(Outcome outcome, String reference, String failureCode) {
    }

    record RefundRequest(String operationId, UUID orderId, Money amount, String reasonCode) {
    }

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public PaymentRefunds(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    public RefundOutcome refund(UUID paymentId, String operationId, UUID orderId, Money amount) {
        JsonNode reply;
        try {
            reply = calls.call(InternalCalls.REFUND, paymentId.toString(), Map.of("paymentId", paymentId,
                    "request", new RefundRequest(operationId, orderId, amount, "BOOKING_REJECTED")))
                    .read(codec, JsonNode.class);
        } catch (InternalCalls.Refusal e) {
            return new RefundOutcome(e.status >= 500 ? Outcome.PENDING : Outcome.FAILED, null,
                    e.body.path("error").path("code").asText("PAYMENT_REJECTED"));
        } catch (RuntimeException unavailable) {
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
