package vn.rmit.roomscanner.cp.booking.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.service.HoldReleaseService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/**
 * Applies replies to requests Booking queued in its outbox (PP-10). PP-08 replies on the same topic are handled
 * by the shared request/reply client and skipped here. The consumer group is shared by every Booking instance,
 * so each reply is applied once; the inbox drops broker redeliveries.
 */
@Component
public class PartnerReplyListener {

    static final String CONSUMER = "booking-service.pp-10";
    private static final Logger log = LoggerFactory.getLogger(PartnerReplyListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final HoldReleaseService releases;
    private final TransactionTemplate transaction;

    public PartnerReplyListener(EnvelopeCodec codec, InboxDeduplicator inbox, HoldReleaseService releases,
                                TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.releases = releases;
        this.transaction = transaction;
    }

    @KafkaListener(id = "booking-partner-replies", topics = "rs.pp.booking.response",
            groupId = "${spring.kafka.consumer.group-id}",
            autoStartup = "${cp.booking.partner-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        try {
            envelope = codec.decode(json);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an invalid message on rs.pp.booking.response: {}", invalid.getMessage());
            return;
        }
        if (!KafkaOperations.PP_10_RELEASE_QUOTE.replyType().equals(envelope.type())) {
            return;
        }
        transaction.executeWithoutResult(status -> inbox.processOnce(CONSUMER, envelope,
                () -> releases.onReply(envelope)));
    }
}
