package vn.rmit.roomscanner.cp.notification.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestionsReady;
import vn.rmit.roomscanner.cp.notification.dto.MembershipStatusChanged;
import vn.rmit.roomscanner.cp.notification.service.EventNotifications;
import vn.rmit.roomscanner.cp.notification.service.MembershipNotifications;

/* Reads Membership's events: status changes (M2-35) and stay suggestions (M2-44). One listener handles both, because
 * two listeners of one group would each get only a part of the topic. The inbox row and the notification commit
 * together. A message that can never be read is logged and skipped, so it does not block the ones after it.
 */
@Component
public class MembershipStatusListener {
    public static final String TOPIC = "rs.cp.membership.events";
    static final String TYPE = "membership.status.changed";
    static final String SUGGESTIONS = "event.suggestions.ready";
    static final String CONSUMER = "notification-service.membership-status";
    private static final Logger log = LoggerFactory.getLogger(MembershipStatusListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final MembershipNotifications memberships;
    private final EventNotifications events;

    public MembershipStatusListener(EnvelopeCodec codec, InboxDeduplicator inbox,
                                    MembershipNotifications memberships, EventNotifications events) {
        this.codec = codec;
        this.inbox = inbox;
        this.memberships = memberships;
        this.events = events;
    }

    @KafkaListener(id = "notification-membership-status", topics = TOPIC,
            groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        boolean valid;
        Runnable action;
        try {
            envelope = codec.decode(json);
            if (TYPE.equals(envelope.type())) {
                MembershipStatusChanged event = codec.convert(envelope.payload(), MembershipStatusChanged.class);
                valid = event.isValid();
                action = () -> memberships.apply(event);
            } else if (SUGGESTIONS.equals(envelope.type())) {
                EventSuggestionsReady event = codec.convert(envelope.payload(), EventSuggestionsReady.class);
                valid = event.isValid();
                action = () -> events.suggest(event);
            } else {
                return; // the topic may carry other Membership events
            }
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an invalid message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (!valid) {
            log.warn("Skipped message {} on {}: a required field is missing", envelope.messageId(), TOPIC);
            return;
        }
        inbox.processOnce(CONSUMER, envelope, action);
    }
}