package vn.rmit.roomscanner.cp.membership.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// A regional event. startDate and endDate are both included. province can be null.
public record RegionalEvent(UUID eventId, String name, String description, String cityCode, String cityName,
                            String province, EventCountry country, String venue, LocalDate startDate,
                            LocalDate endDate, long version) {
    
    // The first moment of the first day, in the event's time zone.
    public Instant startsAt() {
        return startDate.atStartOfDay(country.zone()).toInstant();
    }

    // The last second of the last day, in the event's time zone.
    public Instant endsAt() {
        return endDate.plusDays(1).atStartOfDay(country.zone()).toInstant().minusSeconds(1);
    }

    public boolean hasEndedAt(Instant now) {
        return now.isAfter(endsAt());
    }
}
