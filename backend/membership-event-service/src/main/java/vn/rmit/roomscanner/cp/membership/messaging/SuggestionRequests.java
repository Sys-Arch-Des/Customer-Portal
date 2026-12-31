package vn.rmit.roomscanner.cp.membership.messaging;

import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.PP_07A_EVENT_SUGGESTIONS;

import java.time.Instant;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

/* PP-07a requests to PP, keyed by favourite. They go through the outbox, so a broker outage delays a request but never
 * loses it. RequestReplyClient is not used: it forgets its requests on a restart and drops late replies.
 */
@Component
public class SuggestionRequests {
    // The payload of the contract. It never says who the customer is.
    public record EventDetails(UUID favoriteId, UUID eventId, String eventName, String city, String country,
                               Instant startsAt, Instant endsAt, String searchLink) {
    }

    private final OutboxWriter outbox;

    public SuggestionRequests(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    // Runs inside the caller's transaction. A resend has the same correlationId and a higher attempt.
    public void send(UUID correlationId, UUID favoriteId, RegionalEvent event, int attempt) {
        EventDetails details = new EventDetails(favoriteId, event.eventId(), event.name(), event.city().code(),
                event.city().country(), event.startsAt(), event.endsAt(), event.searchLink());
        outbox.enqueue(PP_07A_EVENT_SUGGESTIONS.requestTopic(), favoriteId.toString(), new KafkaEnvelope<>(
                UUID.randomUUID().toString(), correlationId.toString(), PP_07A_EVENT_SUGGESTIONS.requestType(),
                Instant.now(), attempt, details));
    }

    /* Drops the sends of a favourite that still wait in the outbox, for example while Kafka is down. Runs inside the
     * caller's transaction.
     */
    public void discardUnsent(UUID favoriteId) {
        outbox.discard(PP_07A_EVENT_SUGGESTIONS.requestTopic(), favoriteId.toString());
    }
}
