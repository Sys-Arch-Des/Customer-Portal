package vn.rmit.roomscanner.cp.booking.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;

/** Inbox deduplicates deliveries. The conditional upsert also ignores delayed or reissued versions. */
@Component
public class ReviewEventListener {
    private static final Logger log = LoggerFactory.getLogger(ReviewEventListener.class);
    private final EnvelopeCodec codec;
    private final JdbcClient db;
    private final InboxDeduplicator inbox;

    public ReviewEventListener(EnvelopeCodec codec, JdbcClient db, InboxDeduplicator inbox) {
        this.codec = codec;
        this.db = db;
        this.inbox = inbox;
    }

    record Change(String customerId, String platformId, String bookingId, long version) {}

    @KafkaListener(id = "booking-review-events", topics = "rs.cp.rating.events",
            groupId = "${spring.kafka.consumer.group-id}", autoStartup = "${cp.booking.partner-listener.enabled:true}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        Change change;
        boolean active;
        try {
            envelope = codec.decode(json);
            active = "review.created".equals(envelope.type());
            if (!active && !"review.archived".equals(envelope.type())) return;
            change = codec.convert(envelope.payload(), Change.class);
        } catch (RuntimeException invalid) {
            log.warn("Skipped an unreadable review event");
            return;
        }
        if (change == null || change.version() < 1 || change.customerId() == null
                || change.platformId() == null || change.bookingId() == null) {
            log.warn("Skipped an incomplete review event");
            return;
        }
        inbox.processOnce("booking-service.review-events", envelope, () -> db.sql("""
                INSERT INTO booking_active_review (customer_id, platform_id, booking_id, version, active)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (customer_id, platform_id, booking_id)
                DO UPDATE SET version = EXCLUDED.version, active = EXCLUDED.active
                WHERE booking_active_review.version < EXCLUDED.version
                """).params(change.customerId(), change.platformId(), change.bookingId(), change.version(), active)
                .update());
    }
}
