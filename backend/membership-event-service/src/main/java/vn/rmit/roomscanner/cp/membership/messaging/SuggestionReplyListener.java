package vn.rmit.roomscanner.cp.membership.messaging;

import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.PP_07A_EVENT_SUGGESTIONS;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.dto.Suggestions.Reply;
import vn.rmit.roomscanner.cp.membership.service.SuggestionReplyService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/* The dedicated consumer of PP's event suggestions (CP-EVENT-U02). It has its own consumer group and continues where
 * it stopped, so a reply that arrives during a restart is still handled.
 */
@Component
public class SuggestionReplyListener {
    static final String CONSUMER = "membership-event-service.event-suggestions";
    private static final Logger log = LoggerFactory.getLogger(SuggestionReplyListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final SuggestionReplyService replies;

    public SuggestionReplyListener(EnvelopeCodec codec, InboxDeduplicator inbox, SuggestionReplyService replies) {
        this.codec = codec;
        this.inbox = inbox;
        this.replies = replies;
    }

    @KafkaListener(id = "membership-event-suggestions",
            groupId = "${spring.kafka.consumer.group-id}.event-suggestions",
            topics = "#{T(vn.rmit.roomscanner.cp.messaging.KafkaOperations).PP_07A_EVENT_SUGGESTIONS.replyTopic()}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        UUID correlationId;
        Runnable action;
        try {
            envelope = codec.decode(json);
            if (!PP_07A_EVENT_SUGGESTIONS.replyType().equals(envelope.type())) {
                log.warn("Skipped unknown type {} on {}", envelope.type(), PP_07A_EVENT_SUGGESTIONS.replyTopic());
                return;
            }
            correlationId = UUID.fromString(envelope.correlationId());
            action = action(correlationId, envelope.payload());
        } catch (EnvelopeCodec.InvalidEnvelopeException | IllegalArgumentException invalid) {
            log.warn("Skipped an unreadable PP-07a reply: {}", invalid.getMessage());
            return;
        }
        inbox.processOnce(CONSUMER, envelope, action);
    }

    // A reply has either data or an error, never both (contract §1.3).
    private Runnable action(UUID correlationId, JsonNode payload) {
        boolean hasData = payload.hasNonNull("data");
        if (hasData == payload.hasNonNull("error")) {
            throw new IllegalArgumentException("the payload must have exactly one of data or error");
        }
        if (hasData) {
            Reply reply = codec.convert(payload.get("data"), Reply.class);
            return () -> replies.answered(correlationId, reply);
        }
        ReplyError error = codec.convert(payload.get("error"), ReplyError.class);
        return () -> replies.refused(correlationId, error);
    }
}
