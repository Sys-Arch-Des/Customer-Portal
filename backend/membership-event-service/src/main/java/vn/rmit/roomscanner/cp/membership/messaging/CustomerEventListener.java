package vn.rmit.roomscanner.cp.membership.messaging;

import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.repository.CustomerRepository;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

//Identity's {@code customer.activated}: keeps one row per customer, so CP-04 can tell Standard from unknown.
@Component
public class CustomerEventListener {
    public static final String TOPIC = "rs.cp.identity.events";
    static final String ACTIVATED = "customer.activated";
    static final String CONSUMER = "membership-event-service.customers";
    private static final Logger log = LoggerFactory.getLogger(CustomerEventListener.class);

    record CustomerActivated(UUID customerId, Instant activatedAt) {
    }

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final CustomerRepository customers;

    public CustomerEventListener(EnvelopeCodec codec, InboxDeduplicator inbox, CustomerRepository customers) {
        this.codec = codec;
        this.inbox = inbox;
        this.customers = customers;
    }

    @KafkaListener(id = "membership-customers", topics = TOPIC, groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        CustomerActivated event;
        try {
            envelope = codec.decode(json);
            if (!ACTIVATED.equals(envelope.type())) {
                return; // the topic may carry other Identity events
            }
            event = codec.convert(envelope.payload(), CustomerActivated.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an unreadable message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (event.customerId() == null || event.activatedAt() == null) {
            log.error("Skipped {} {}: a required field is missing", ACTIVATED, envelope.messageId());
            return;
        }
        inbox.processOnce(CONSUMER, envelope, () -> customers.add(event.customerId(), event.activatedAt()));
    }
}
