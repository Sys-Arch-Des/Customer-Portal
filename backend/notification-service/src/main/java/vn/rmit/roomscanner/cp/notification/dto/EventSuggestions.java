package vn.rmit.roomscanner.cp.notification.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// What a stay suggestion shows besides its text (contract HTTP-14). Stored in {@code notification.details}.
public record EventSuggestions(UUID eventId, UUID favoriteId, Event event, List<Provider> suggestedProviders,
                               String searchLink) {
    // For notifications that are not a stay suggestion.
    public static final EventSuggestions NONE = new EventSuggestions(null, null, null, null, null);

    public record Event(String name, String city, String cityName, String country, String venue, LocalDate startDate,
                        LocalDate endDate, Instant startsAt, Instant endsAt) {
    }

    // logoUrl and overallRating can be null.
    public record Provider(String providerId, String name, String category, String logoUrl, Money pricePerNight,
                           Double overallRating) {
    }

    // {@code amount} is in minor units.
    public record Money(long amount, String currency) {
    }
}
