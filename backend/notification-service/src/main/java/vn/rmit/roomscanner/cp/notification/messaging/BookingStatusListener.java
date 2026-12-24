package vn.rmit.roomscanner.cp.notification.messaging;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.notification.dto.BookingStatusChanged;
import vn.rmit.roomscanner.cp.notification.service.BookingStatusService;

/* Reads Booking's status events (contract §8.16). The inbox row, the version and the notifications commit
 * together. A message that can never be read is logged and skipped, so it does not block the ones after it.
 */
@Component
public class BookingStatusListener {
    public static final String TOPIC = "rs.cp.booking.events";
    static final String TYPE = "booking.status.changed";
    static final String CONSUMER = "notification-service.booking-status";

    private static final Logger log = LoggerFactory.getLogger(BookingStatusListener.class);

    private final EnvelopeCodec codec;
    private final InboxDeduplicator inbox;
    private final BookingStatusService bookings;

    public BookingStatusListener(EnvelopeCodec codec, InboxDeduplicator inbox, BookingStatusService bookings) {
        this.codec = codec;
        this.inbox = inbox;
        this.bookings = bookings;
    }

    @KafkaListener(id = "notification-booking-status", topics = TOPIC,
            groupId = "${spring.kafka.consumer.group-id}")
    public void onMessage(String json) {
        KafkaEnvelope<JsonNode> envelope;
        BookingStatusChanged event;
        try {
            envelope = codec.decode(json);
            if (!TYPE.equals(envelope.type())) {
                return; // the topic may carry other Booking events
            }
            event = codec.convert(envelope.payload(), BookingStatusChanged.class);
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Skipped an invalid message on {}: {}", TOPIC, invalid.getMessage());
            return;
        }
        if (!event.isValid()) {
            log.warn("Skipped message {} on {}: a required field is missing or too long", envelope.messageId(), TOPIC);
            return;
        }
        inbox.processOnce(CONSUMER, envelope, () -> bookings.apply(event));
    }
}
