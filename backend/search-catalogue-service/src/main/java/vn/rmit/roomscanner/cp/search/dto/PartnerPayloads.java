package vn.rmit.roomscanner.cp.search.dto;

import java.time.LocalDate;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonInclude;

/** PP-01 to PP-03 request payloads. These records intentionally mirror the partner contract. */
public final class PartnerPayloads {

    private PartnerPayloads() {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SearchCriteriaPayload(String country, String city, LocalDate checkIn, LocalDate checkOut,
                                       int adults, int children, int rooms, String q, List<String> roomTypes,
                                       List<String> categories, List<String> amenities) {
        public static SearchCriteriaPayload from(SearchCriteria criteria) {
            return new SearchCriteriaPayload(criteria.country(), criteria.city(), criteria.checkIn(),
                    criteria.checkOut(), criteria.adultsOrDefault(), criteria.children() == null ? 0 : criteria.children(),
                    criteria.rooms() == null ? 1 : criteria.rooms(), criteria.q(), criteria.roomTypes(),
                    criteria.categories(), criteria.amenities());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProviderSearchRequest(String country, String city, LocalDate checkIn, LocalDate checkOut,
                                        int adults, int children, int rooms, String q, List<String> roomTypes,
                                        List<String> categories, List<String> amenities, String cursor, int limit) {
        public static ProviderSearchRequest from(SearchCriteria criteria, String cursor, int limit) {
            SearchCriteriaPayload payload = SearchCriteriaPayload.from(criteria);
            return new ProviderSearchRequest(payload.country(), payload.city(), payload.checkIn(),
                    payload.checkOut(), payload.adults(), payload.children(), payload.rooms(), payload.q(),
                    payload.roomTypes(), payload.categories(), payload.amenities(), cursor, limit);
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record ProviderRoomsRequest(String providerId, SearchCriteriaPayload criteria) {
    }

    public record RoomDetailsRequest(String roomId, LocalDate checkIn, LocalDate checkOut) {
    }
}
