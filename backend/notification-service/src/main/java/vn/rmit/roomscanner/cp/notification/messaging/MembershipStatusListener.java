package vn.rmit.roomscanner.cp.notification.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.notification.dto.MembershipStatusChanged;
import vn.rmit.roomscanner.cp.notification.service.MembershipNotifications;

/* Reads Membership's status events (M2-35). The inbox row and the queued email commit together. A message that can
 * never be read is logged and skipped, so it does not block the ones after it.
 */
@Component
public class MembershipStatusListener {
    public static final String TOPIC = "rs.cp.membership.events";
    static final String TYPE = "membership.status.changed";
    static final String CONSUMER = "notification-service.membership-status";
    private static final Logger log = LoggerFactory.getLogger(MembershipStatusListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final MembershipNotifications memberships;

    public MembershipStatusListener(EnvelopeCodec codec, InboxDeduplicator inbox,
                                    MembershipNotifications memberships) {
        this.codec = codec;
        this.inbox = inbox;
        this.memberships = memberships;
    }

    @KafkaListener(id = "notification-membership-status", topics = TOPIC,
            groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        MembershipStatusChanged event;
        try {
            envelope = codec.decode(json);
            if (!TYPE.equals(envelope.type())) {
                return; // the topic may carry other Membership events
            }
            event = codec.convert(envelope.payload(), MembershipStatusChanged.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an invalid message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (!event.isValid()) {
            log.warn("Skipped message {} on {}: a required field is missing", envelope.messageId(), TOPIC);
            return;
        }
        inbox.processOnce(CONSUMER, envelope, () -> memberships.apply(event));
    }
}
