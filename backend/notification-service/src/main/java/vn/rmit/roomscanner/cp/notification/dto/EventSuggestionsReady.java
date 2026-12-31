package vn.rmit.roomscanner.cp.notification.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// Payload of {@code event.suggestions.ready}. Membership already checked the favourite, the event and Premium.
public record EventSuggestionsReady(UUID favoriteId, UUID customerId, UUID eventId, String eventName, String city,
                                    String cityName, String country, String venue, LocalDate startDate,
                                    LocalDate endDate, Instant startsAt, Instant endsAt, String searchLink,
                                    List<EventSuggestions.Provider> providers) {
    public boolean isValid() {
        return favoriteId != null && customerId != null && eventId != null && eventName != null && city != null
                && cityName != null && country != null && venue != null && startDate != null && endDate != null
                && startsAt != null && endsAt != null && searchLink != null && providers != null;
    }

    // Values of the {@code {{...}}} placeholders in the EVENT_SUGGESTIONS template.
    public Map<String, String> templateValues() {
        return Map.of("event", eventName, "venue", venue, "city", cityName, "start", startDate.toString(),
                "end", endDate.toString());
    }

    public EventSuggestions details() {
        return new EventSuggestions(eventId, favoriteId, new EventSuggestions.Event(eventName, city, cityName, country,
                venue, startDate, endDate, startsAt, endsAt), providers, searchLink);
    }
}
