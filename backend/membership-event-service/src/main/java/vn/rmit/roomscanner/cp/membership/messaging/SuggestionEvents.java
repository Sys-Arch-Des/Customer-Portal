package vn.rmit.roomscanner.cp.membership.messaging;

import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.dto.Suggestions.Provider;
import vn.rmit.roomscanner.cp.membership.dto.Suggestions.Ready;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;

// Tells Notification to show the suggestions to one customer. It uses the topic Notification already reads.
@Component
public class SuggestionEvents {
    public static final String READY = "event.suggestions.ready";

    private final OutboxWriter outbox;

    public SuggestionEvents(OutboxWriter outbox) {
        this.outbox = outbox;
    }

    // Runs inside the caller's transaction.
    public void ready(UUID favoriteId, UUID customerId, RegionalEvent event, List<Provider> providers) {
        outbox.enqueue(MembershipEvents.TOPIC, customerId.toString(), KafkaEnvelope.event(READY,
                favoriteId.toString(), new Ready(favoriteId, customerId, event.eventId(), event.name(),
                        event.city().code(), event.city().name(), event.city().country(), event.venue(),
                        event.startDate(), event.endDate(), event.startsAt(), event.endsAt(), event.searchLink(),
                        providers)));
    }
}
