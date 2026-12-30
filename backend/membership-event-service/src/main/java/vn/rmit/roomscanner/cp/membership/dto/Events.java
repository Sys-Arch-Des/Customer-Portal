package vn.rmit.roomscanner.cp.membership.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import com.fasterxml.jackson.annotation.JsonProperty;

import vn.rmit.roomscanner.cp.membership.domain.EventCity;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;

// REST shapes of the regional events API (contract §7).
public final class Events {
    private Events() {
    }

    public record Items<T>(List<T> items) {
    }

    // HTTP-12 body. In a PATCH, a missing field keeps its value and an empty province removes it.
    // The country and the time zone come from the city.
    public record EventInput(String name, String description, String city, String province, String venue,
                             LocalDate startDate, LocalDate endDate) {
    }

    public record CityView(String code, String name, String country) {
        public static CityView of(EventCity city) {
            return new CityView(city.code(), city.name(), city.country());
        }
    }

    // HTTP-11: an event as a Premium customer sees it. city is the code, for example hcmc.
    public record EventView(UUID eventId, String name, String description, String city, String cityName,
                            String province, String country, String venue, LocalDate startDate, LocalDate endDate,
                            Instant startsAt, Instant endsAt, @JsonProperty("isFavourite") boolean favourite) {
        public static EventView of(RegionalEvent event, boolean favourite) {
            return new EventView(event.eventId(), event.name(), event.description(), event.city().code(),
                    event.city().name(), event.province(), event.city().country(), event.venue(), event.startDate(),
                    event.endDate(), event.startsAt(), event.endsAt(), favourite);
        }
    }

    // HTTP-13. favoriteId is spelled as in the contract, because PP receives it too (PP-07a).
    public record FavouriteView(UUID favoriteId, UUID eventId, @JsonProperty("isFavourite") boolean favourite,
                                String suggestionStatus) {
    }

    // An event as the admin sees it. city is the code, for example hcmc.
    public record AdminEventView(UUID eventId, String name, String description, String city, String cityName,
                                 String province, String country, String venue, LocalDate startDate,
                                 LocalDate endDate, Instant startsAt, Instant endsAt, long favouriteCount) {
        public static AdminEventView of(RegionalEvent event, long favouriteCount) {
            return new AdminEventView(event.eventId(), event.name(), event.description(), event.city().code(),
                    event.city().name(), event.province(), event.city().country(), event.venue(), event.startDate(),
                    event.endDate(), event.startsAt(), event.endsAt(), favouriteCount);
        }
    }
}
