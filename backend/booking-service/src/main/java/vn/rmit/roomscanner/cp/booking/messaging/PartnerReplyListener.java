package vn.rmit.roomscanner.cp.booking.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.service.CancellationService;
import vn.rmit.roomscanner.cp.booking.service.HoldReleaseService;
import vn.rmit.roomscanner.cp.booking.service.PaidBookingService;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/**
 * Applies replies to requests Booking queued in its outbox (PP-10, PP-04, PP-06b, PP-05). PP-08 replies on the same topic are handled
 * by the shared request/reply client and skipped here. The consumer group is shared by every Booking instance,
 * so each reply is applied once; the inbox drops broker redeliveries.
 */
@Component
public class PartnerReplyListener {

    static final String CONSUMER = "booking-service.pp-10";
    static final String DECISIONS = "booking-service.pp-04-06b";
    static final String CANCELLATIONS = "booking-service.pp-05";
    private static final Logger log = LoggerFactory.getLogger(PartnerReplyListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final HoldReleaseService releases;
    private final PaidBookingService decisions;
    private final CancellationService cancellations;
    private final TransactionTemplate transaction;

    public PartnerReplyListener(EnvelopeCodec codec, InboxDeduplicator inbox, HoldReleaseService releases,
                                PaidBookingService decisions, CancellationService cancellations,
                                TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.releases = releases;
        this.decisions = decisions;
        this.cancellations = cancellations;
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
        String type = envelope.type();
        if (KafkaOperations.PP_10_RELEASE_QUOTE.replyType().equals(type)) {
            transaction.executeWithoutResult(status -> inbox.processOnce(CONSUMER, envelope,
                    () -> releases.onReply(envelope)));
        } else if (KafkaOperations.PP_04_CREATE_BOOKING.replyType().equals(type)
                || KafkaOperations.PP_06B_LOOKUP_ORDER.replyType().equals(type)) {
            transaction.executeWithoutResult(status -> inbox.processOnce(DECISIONS, envelope,
                    () -> decisions.onReply(envelope)));
        } else if (KafkaOperations.PP_05_CANCEL_BOOKING.replyType().equals(type)) {
            transaction.executeWithoutResult(status -> inbox.processOnce(CANCELLATIONS, envelope,
                    () -> cancellations.onReply(envelope)));
        }
    }
}
