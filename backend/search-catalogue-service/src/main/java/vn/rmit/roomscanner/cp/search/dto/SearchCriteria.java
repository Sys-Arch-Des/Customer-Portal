package vn.rmit.roomscanner.cp.search.dto;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import org.springframework.format.annotation.DateTimeFormat;

import com.fasterxml.jackson.annotation.JsonIgnore;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Search filters shared by HTTP-15 and HTTP-16 (CP contract v0.6 §6, PP contract v0.6 §3.1).
 * Search carries no guest counts; CP collects adults, children and room quantity at the quote (CP-BOOK-S02).
 */
public record SearchCriteria(
        @NotBlank @Pattern(regexp = "[A-Za-z]{2}") String country,
        @NotBlank String city,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
        @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut,
        String q,
        List<String> roomTypes,
        List<String> categories,
        List<String> amenities) {

    private static final Set<String> ROOM_TYPES = Set.of("BUNK_BED", "SINGLE_TWIN_BED", "DOUBLE_BED");
    private static final Set<String> CATEGORIES = Set.of("RESORT", "HOTEL", "MOTEL_HOSTEL", "HOMESTAY");
    private static final Set<String> AMENITIES = Set.of("FREE_WIFI", "PRIVATE_BATHROOM", "AIR_CONDITIONING",
            "DISABLED_FACILITIES", "KITCHEN", "WASHING_MACHINE", "PETS_ALLOWED");

    @AssertTrue(message = "checkOut must be after checkIn")
    @JsonIgnore
    public boolean isDateRangeValid() {
        return checkIn == null || checkOut == null || checkOut.isAfter(checkIn);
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
