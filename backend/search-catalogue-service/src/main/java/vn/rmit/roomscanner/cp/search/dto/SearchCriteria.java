package vn.rmit.roomscanner.cp.search.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.springframework.format.annotation.DateTimeFormat;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.groups.Default;

/** Search filters shared by HTTP-15 and HTTP-16. Optional guest defaults are applied before sending PP requests. */
public record SearchCriteria(
        @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String country,
        @NotBlank String city,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut,
        @NotNull(groups = ProviderSearch.class) @Min(1) Integer adults,
        @Min(0) Integer children,
        @Min(1) Integer rooms,
        String q,
        List<String> roomTypes,
        List<String> categories,
        List<String> amenities) {

    /** CP contract D25 (PP v0.6.2). */
    public static final int MAX_NIGHTS = 30;
    /** Los Angeles rolls over last among supported VN/US cities. PP-08 checks the exact property date. */
    public static final java.time.ZoneId PROPERTY_ZONE = java.time.ZoneId.of("America/Los_Angeles");

    private static final Set<String> ROOM_TYPES = Set.of("BUNK_BED", "SINGLE_TWIN_BED", "DOUBLE_BED");
    private static final Set<String> CATEGORIES = Set.of("RESORT", "HOTEL", "MOTEL_HOSTEL", "HOMESTAY");
    private static final Set<String> AMENITIES = Set.of("FREE_WIFI", "PRIVATE_BATHROOM", "AIR_CONDITIONING",
            "DISABLED_FACILITIES", "KITCHEN", "WASHING_MACHINE", "PETS_ALLOWED");

    /** HTTP-15 adds a required adult count to the shared validation rules. */
    public interface ProviderSearch extends Default {
    }

    /** HTTP-16 allows a room lookup without guest counts and defaults to one adult. */
    public int adultsOrDefault() {
        return adults == null ? 1 : adults;
    }

    @AssertTrue(message = "checkOut must be after checkIn")
    @JsonIgnore
    public boolean isDateRangeValid() {
        return checkIn == null || checkOut == null || checkOut.isAfter(checkIn);
    }

    @AssertTrue(message = "A stay can be at most 30 nights")
    @JsonIgnore
    public boolean isStayLengthValid() {
        return checkIn == null || checkOut == null || !checkOut.isAfter(checkIn)
                || java.time.temporal.ChronoUnit.DAYS.between(checkIn, checkOut) <= MAX_NIGHTS;
    }

    @AssertTrue(message = "rooms must be between 1 and the total number of guests")
    @JsonIgnore
    public boolean isRoomCountValid() {
        if (adultsOrDefault() < 1 || (children != null && children < 0)
                || (rooms != null && rooms < 1)) {
            return true; // The field-level constraints report these cases.
        }
        long guestCount = (long) adultsOrDefault() + (children == null ? 0 : children);
        int roomCount = rooms == null ? 1 : rooms;
        return roomCount <= guestCount;
    }

    @AssertTrue(message = "roomTypes, categories or amenities contains an unsupported value")
    @JsonIgnore
    public boolean isFiltersValid() {
        return containsOnly(roomTypes, ROOM_TYPES) && containsOnly(categories, CATEGORIES)
                && containsOnly(amenities, AMENITIES);
    }

    private static boolean containsOnly(List<String> values, Set<String> allowed) {
        return values == null || values.stream().allMatch(value -> value != null && allowed.contains(value));
    }
}
