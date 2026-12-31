package vn.rmit.roomscanner.cp.membership.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// A regional event. startDate and endDate are both included. province can be null.
public record RegionalEvent(UUID eventId, String name, String description, EventCity city, String province,
                            String venue, LocalDate startDate, LocalDate endDate, long version) {

    // The first moment of the first day, in the city's time zone.
    public Instant startsAt() {
        return startDate.atStartOfDay(city.zone()).toInstant();
    }

    // The last second of the last day, in the city's time zone.
    public Instant endsAt() {
        return endDate.plusDays(1).atStartOfDay(city.zone()).toInstant().minusSeconds(1);
    }

    // The two-month milestone of CP-EVENT-U03: an event on 12 April 2027 is due on 11 February 2027 (60 days).
    public Instant suggestionsDueAt() {
        return startDate.minusDays(60).atStartOfDay(city.zone()).toInstant();
    }

    // CP's search page for the event's city.
    public String searchLink() {
        return "/search?country=" + city.country() + "&city=" + city.code();
    }

    public boolean hasEndedAt(Instant now) {
        return now.isAfter(endsAt());
    }
}
