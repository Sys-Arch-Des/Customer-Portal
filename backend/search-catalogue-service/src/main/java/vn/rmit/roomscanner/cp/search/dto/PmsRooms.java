package vn.rmit.roomscanner.cp.search.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.Money;

/** PMS v1.0 listings. Expose public fields only, never the publication grants or message envelope. */
public final class PmsRooms {
    private PmsRooms() {}

    public record Ref(String platformId, String entityId) {}
    public record Address(String line, String district) {}
    public record Rules(Integer minNights, Integer maxNights, Integer minLeadTimeHours,
                        Integer maxLeadTimeDays, Integer maxQuantity) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Listing(Ref room, Ref provider, Ref branch, String roomName, String providerName,
                          String roomType, String country, String cityCode, String cityName,
                          String propertyTimeZone, int capacity, int availableQuantity,
                          List<String> amenities, List<String> images, Money priceHintPerNight,
                          String description, Double sizeSqm, Address address, String checkInTime,
                          String checkOutTime, Rules bookingRules) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Page(List<Listing> items, String nextCursor, List<String> unavailableSourcePlatformIds) {}
}
