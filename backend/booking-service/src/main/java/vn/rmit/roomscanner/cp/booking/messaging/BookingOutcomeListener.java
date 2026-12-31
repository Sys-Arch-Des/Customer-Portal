package vn.rmit.roomscanner.cp.booking.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.Snapshot;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.service.ReservationSnapshots;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/**
 * CP-01 {@code booking.outcome.changed} on {@code rs.pp.booking.outcome} (contract §8.11). A snapshot is applied
 * only when its {@code reservationVersion} is newer than the stored one; the inbox, the snapshot and the events it
 * causes commit together.
 */
@Component
public class BookingOutcomeListener {

    static final String CONSUMER = "booking-service.cp-01";
    private static final Logger log = LoggerFactory.getLogger(BookingOutcomeListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final PaidOrderRepository orders;
    private final ReservationSnapshots snapshots;
    private final TransactionTemplate transaction;

    public BookingOutcomeListener(EnvelopeCodec codec, InboxDeduplicator inbox, PaidOrderRepository orders,
                                  ReservationSnapshots snapshots, TransactionTemplate transaction) {
        this.codec = codec;
        this.inbox = inbox;
        this.orders = orders;
        this.snapshots = snapshots;
        this.transaction = transaction;
    }

    @KafkaListener(id = "booking-cp-01", topics = "rs.pp.booking.outcome", groupId = "${spring.kafka.consumer.group-id}",
            autoStartup = "${cp.booking.partner-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        Snapshot snapshot;
        try {
            envelope = codec.decode(json);
            if (!KafkaOperations.CP_01_BOOKING_OUTCOME.type().equals(envelope.type())) {
                return;
            }
            snapshot = codec.convert(envelope.payload(), Snapshot.class);
        } catch (RuntimeException invalid) {
            log.warn("Skipped an unreadable message on rs.pp.booking.outcome: {}", invalid.getMessage());
            return;
        }
        java.util.UUID orderId = ReservationSnapshots.orderIdOf(snapshot.orderId());
        if (orderId == null) {
            log.warn("Skipped CP-01 {}: orderId is not a CP order", envelope.messageId());
            return;
        }
        transaction.executeWithoutResult(status -> inbox.processOnce(CONSUMER, envelope,
                () -> orders.lock(orderId).filter(order -> !order.shared()).ifPresentOrElse(order -> snapshots.apply(order, snapshot,
                        envelope.messageId()), () -> log.warn("CP-01 {} names unknown order {}", envelope.messageId(),
                        orderId))));
    }
}
