package vn.rmit.roomscanner.cp.booking.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.service.PaidBookingService;
import vn.rmit.roomscanner.cp.booking.service.PaidBookingService.PaymentSucceeded;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/**
 * Payment's CP-internal {@code rs.cp.payment.events} (M2-19). The inbox row and the PP-04 it queues commit
 * together; a redelivery is dropped by messageId and a second event for the order by its status.
 */
@Component
public class PaymentEventListener {

    public static final String TOPIC = "rs.cp.payment.events";
    static final String SUCCEEDED = "payment.attempt.succeeded";
    static final String CONSUMER = "booking-service.payment-events";
    private static final Logger log = LoggerFactory.getLogger(PaymentEventListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final PaidBookingService bookings;
    private final TransactionTemplate transaction;

    public PaymentEventListener(EnvelopeCodec codec, InboxDeduplicator inbox, PaidBookingService bookings,
                                TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.bookings = bookings;
        this.transaction = transaction;
    }

    @KafkaListener(id = "booking-payment-events", topics = TOPIC, groupId = "${spring.kafka.consumer.group-id}",
            autoStartup = "${cp.booking.partner-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        PaymentSucceeded event;
        try {
            envelope = codec.decode(json);
            if (!SUCCEEDED.equals(envelope.type())) {
                return;
            }
            event = codec.convert(envelope.payload(), PaymentSucceeded.class);
        } catch (RuntimeException invalid) {
            log.warn("Skipped an unreadable message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (event.paymentId() == null || event.purposeRefId() == null || event.customerId() == null) {
            log.warn("Skipped {} {}: a required field is missing", SUCCEEDED, envelope.messageId());
            return;
        }
        transaction.executeWithoutResult(status -> inbox.processOnce(CONSUMER, envelope,
                () -> bookings.onPaymentSucceeded(event, envelope.messageId())));
    }
}
