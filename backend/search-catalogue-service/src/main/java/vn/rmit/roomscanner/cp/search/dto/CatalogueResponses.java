package vn.rmit.roomscanner.cp.search.dto;

import java.util.List;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/** Typed PP reply data. Unknown partner additions are ignored so additive contract changes remain compatible. */
public final class CatalogueResponses {

    private CatalogueResponses() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Money(long amount, String currency) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderSummary(String platformId, String providerId, String name, String logoUrl, String city,
                                  String country, String category, List<String> roomTypes, List<String> amenities,
                                  int availableQuantity, Money minPricePerNight, Double overallRating,
                                  int ratingCount) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderPage(List<ProviderSummary> items, String nextCursor) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Room(String roomId, String branchId, String name, String roomType, int capacity,
                       int availableQuantity, Money pricePerNight, List<String> images, List<String> amenities) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ProviderRooms(ProviderSummary provider, List<Room> rooms) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RoomDetail(String roomId, String branchId, String name, String roomType, int capacity,
                             Integer availableQuantity, Money pricePerNight, List<String> images, List<String> amenities,
                             String platformId, String providerId, String description, String branchAddress) {
    }
}
