package vn.rmit.roomscanner.cp.payment.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.payment.service.PaymentOperationService;

/**
 * PP-09 {@code payment.operation.request} on {@code rs.cp.payment.command.request} (M2-40, contract §8.8). The
 * inbox row, the stored command and its acknowledgement commit together; a broker redelivery is dropped by
 * messageId, a PP resend (new messageId, same operationId) replays the stored state. The operation itself runs
 * after that commit, so a slow Booking or PayPal never holds the inbox transaction.
 */
@Component
public class PaymentOperationListener {

    public static final String TOPIC = KafkaOperations.PP_09_PAYMENT_OPERATION.requestTopic();
    private static final Logger log = LoggerFactory.getLogger(PaymentOperationListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final PaymentOperationService operations;
    private final TransactionTemplate transaction;

    public PaymentOperationListener(EnvelopeCodec codec, InboxDeduplicator inbox, PaymentOperationService operations,
                                    TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.operations = operations;
        this.transaction = transaction;
    }

    @KafkaListener(id = "payment-operation-requests", topics = "rs.cp.payment.command.request",
            groupId = "${spring.kafka.consumer.group-id}",
            autoStartup = "${cp.payment.operation-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        try {
            envelope = codec.decode(json);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            // Without a valid envelope there is no correlationId to reply to.
            log.warn("Skipped an unreadable message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        transaction.executeWithoutResult(status -> inbox.processOnce(PaymentOperationService.CONSUMER, envelope,
                () -> operations.accept(envelope)));
        // Also after a redelivery: an operation left open (crash, Booking or PayPal down) moves on now.
        JsonNode operationId = envelope.payload().path("operationId");
        if (operationId.isTextual()
                && KafkaOperations.PP_09_PAYMENT_OPERATION.requestType().equals(envelope.type())) {
            operations.processIfOpen(operationId.asText());
        }
    }
}
