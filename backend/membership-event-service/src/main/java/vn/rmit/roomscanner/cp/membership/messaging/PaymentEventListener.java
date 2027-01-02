package vn.rmit.roomscanner.cp.membership.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.service.ActivationService;
import vn.rmit.roomscanner.cp.membership.service.ActivationService.PaymentSucceeded;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/* Payment's CP-internal {@code rs.cp.payment.events}, for payments whose purpose is MEMBERSHIP. The inbox row and the
 * activation commit together, so a redelivery changes nothing and a crash loses nothing.
 */
@Component
public class PaymentEventListener {
    public static final String TOPIC = "rs.cp.payment.events";
    static final String SUCCEEDED = "payment.attempt.succeeded";
    static final String CONSUMER = "membership-event-service.payment-events";
    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final ActivationService activations;

    public PaymentEventListener(EnvelopeCodec codec, InboxDeduplicator inbox, ActivationService activations) {
        this.codec = codec;
        this.inbox = inbox;
        this.activations = activations;
    }

    @KafkaListener(id = "membership-payment-events", topics = TOPIC,
            groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        PaymentSucceeded payment;
        try {
            envelope = codec.decode(json);
            // Booking's payments share this topic.
            if (!SUCCEEDED.equals(envelope.type())
                    || !"MEMBERSHIP".equals(envelope.payload().path("purpose").asText())) {
                return;
            }
            payment = codec.convert(envelope.payload(), PaymentSucceeded.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an unreadable message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (payment.paymentId() == null || payment.purposeRefId() == null || payment.customerId() == null
                || payment.amount() == null) {
            log.error("Skipped {} {}: a required field is missing", SUCCEEDED, envelope.messageId());
            return;
        }
        inbox.processOnce(CONSUMER, envelope, () -> activations.activate(payment));
    }
}
