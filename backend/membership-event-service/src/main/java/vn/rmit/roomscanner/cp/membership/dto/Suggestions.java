package vn.rmit.roomscanner.cp.membership.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;

// Messages about stay suggestions: PP's answer and what Membership tells Notification.
public class Suggestions {
    private Suggestions() {
    }

    // One suggested provider (contract EventProvider). logoUrl and overallRating can be null.
    public record Provider(String providerId, String name, String category, String logoUrl, Money pricePerNight,
                           Double overallRating) {

        public boolean hasRequiredFields() {
            return providerId != null && name != null && !name.isBlank() && pricePerNight != null
                    && pricePerNight.amount() > 0 && pricePerNight.currency() != null;
        }

        // A browser on an https page only loads https images.
        public Provider withSafeLogo() {
            boolean safe = logoUrl != null && logoUrl.startsWith("https://");
            return new Provider(providerId, name, category, safe ? logoUrl : null, pricePerNight, overallRating);
        }
    }

    // The data of PP's reply. The other event details are CP's own, so they are not read from it.
    public record Reply(UUID favoriteId, UUID eventId, List<Provider> providers) {
    }

    // event.suggestions.ready: everything Notification shows, so it never has to ask for more.
    public record Ready(UUID favoriteId, UUID customerId, UUID eventId, String eventName, String city, String cityName,
                        String country, String venue, LocalDate startDate, LocalDate endDate, Instant startsAt,
                        Instant endsAt, String searchLink, List<Provider> providers) {
    }
}
