package vn.rmit.roomscanner.cp.payment.messaging;

import static vn.rmit.roomscanner.cp.messaging.InternalOperations.PAYMENT_CHECKOUT;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalOperations;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.CheckoutRequest;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;

/* Answers {@code payment.checkout.request} from other CP services (BE-U02, M2-35). A resend carries the same
 * {@code attemptKey}, so it gets the same attempt and PayPal order; no inbox is needed.
 */
@Component
public class CheckoutRequestListener {
    private static final Logger log = LoggerFactory.getLogger(CheckoutRequestListener.class);

    private final InternalResponder rpc;
    private final CheckoutService checkouts;

    public CheckoutRequestListener(InternalResponder rpc, CheckoutService checkouts) {
        this.rpc = rpc;
        this.checkouts = checkouts;
    }

    //One thread per partition, because each checkout waits for PayPal
    @KafkaListener(id = "payment-checkout-requests", topics = InternalOperations.PAYMENT_CHECKOUT_REQUEST_TOPIC,
            groupId = "${spring.kafka.consumer.group-id:rs.cp.payment}", concurrency = "3",
            autoStartup = "${cp.internal.enabled:true}")
    public void onRequest(ConsumerRecord<String, String> record) {
        KafkaEnvelope<JsonNode> request;
        try {
            request = rpc.codec().decode(record.value());
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an unreadable checkout request at partition {} offset {}: {}", record.partition(),
                    record.offset(), invalid.getMessage());
            return;
        }
        if (!PAYMENT_CHECKOUT.requestType().equals(request.type())) {
            log.warn("Skipped unknown type {} on {}", request.type(), record.topic());
            return;
        }
        // One consumer for both callers. Booking needs its stay fields, five-second deadline
        // and status/body reply. Membership uses purposeRefId and a typed data/error reply.
        if ("BOOKING".equals(request.payload().path("purpose").asText())) {
            rpc.handle(request, InternalCalls.CHECKOUT, this::booking);
            return;
        }
        rpc.sender().send(PAYMENT_CHECKOUT.replyTopic(), record.key(),
                request.reply(PAYMENT_CHECKOUT.replyType(), answer(request.payload()))).join();
    }

    private InternalCalls.Result booking(JsonNode payload) {
        try {
            return rpc.ok(checkouts.startBookingPayment(rpc.codec().convert(payload, BookingPaymentRequest.class)));
        } catch (PaymentException refused) {
            return rpc.error(refused.status().value(), refused.code(), refused.getMessage());
        }
    }

    private ReplyPayload<Checkout> answer(JsonNode payload) {
        try {
            return ReplyPayload.ok(checkouts.start(rpc.codec().convert(payload, CheckoutRequest.class)));
        } catch (PaymentException refused) {
            return ReplyPayload.failed(new ReplyError(refused.code(), refused.getMessage(), refused.retryable()));
        } catch (EnvelopeCodec.InvalidEnvelopeException malformed) {
            return ReplyPayload.failed(new ReplyError("VALIDATION_ERROR", "The checkout request is malformed.", false));
        } catch (RuntimeException failure) {
            log.error("Checkout request failed", failure);
            return ReplyPayload.failed(new ReplyError("TEMPORARILY_UNAVAILABLE",
                    "Payments are temporarily unavailable. Try again in a moment.", true));
        }
    }
}
