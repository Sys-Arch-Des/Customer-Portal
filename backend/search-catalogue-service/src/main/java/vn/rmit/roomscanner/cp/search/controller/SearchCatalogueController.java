package vn.rmit.roomscanner.cp.search.controller;

import java.time.Clock;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.format.annotation.DateTimeFormat;
import vn.rmit.roomscanner.cp.search.dto.ApiEnvelope;
import vn.rmit.roomscanner.cp.search.dto.ApiError;
import vn.rmit.roomscanner.cp.search.dto.ApiErrorEnvelope;
import vn.rmit.roomscanner.cp.search.dto.SearchCriteria;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Ref;
import vn.rmit.roomscanner.cp.search.service.SearchApiException;
import vn.rmit.roomscanner.cp.search.service.SearchCatalogueService;

/** Public customer catalogue routes HTTP-15 through HTTP-17. */
@Validated
@RestController
@RequestMapping("/api/v1")
public class SearchCatalogueController {

    private final SearchCatalogueService catalogueService;
    private final Clock clock;

    public SearchCatalogueController(SearchCatalogueService catalogueService, Clock clock) {
        this.catalogueService = catalogueService;
        this.clock = clock;
    }

    @GetMapping("/providers")
    public CompletionStage<ResponseEntity<?>> searchProviders(
            @Validated(SearchCriteria.ProviderSearch.class) @ModelAttribute SearchCriteria criteria,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) String partnerCursor,
            @RequestParam(defaultValue = "10") Integer limit) {
        SearchApiException pastDate = pastCheckIn(criteria.checkIn());
        if (pastDate != null) return respond(CompletableFuture.failedFuture(pastDate));
        return respond(catalogueService.search(criteria, cursor, partnerCursor, limit));
    }

    @GetMapping("/providers/{providerId}/rooms")
    public CompletionStage<ResponseEntity<?>> listProviderRooms(@PathVariable String providerId,
            @Valid @ModelAttribute SearchCriteria criteria) {
        SearchApiException pastDate = pastCheckIn(criteria.checkIn());
        if (pastDate != null) return respond(CompletableFuture.failedFuture(pastDate));
        return respond(catalogueService.listProviderRooms(providerId, criteria));
    }

    @GetMapping("/rooms/{roomId}")
    public CompletionStage<ResponseEntity<?>> getRoom(@PathVariable String roomId,
            @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
            @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut,
            @RequestParam(required = false) String platformId,
            @RequestParam(defaultValue = "2") int adults,
            @RequestParam(defaultValue = "0") int children,
            @RequestParam(defaultValue = "1") int rooms) {
        if (!checkOut.isAfter(checkIn)) {
            return respond(java.util.concurrent.CompletableFuture.failedFuture(
                    new SearchApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                            "VALIDATION_ERROR", "checkOut must be after checkIn", false)));
        }
        if (ChronoUnit.DAYS.between(checkIn, checkOut) > SearchCriteria.MAX_NIGHTS) {
            return respond(CompletableFuture.failedFuture(new SearchApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "VALIDATION_ERROR", "A stay can be at most 30 nights", false)));
        }
        SearchApiException pastDate = pastCheckIn(checkIn);
        if (pastDate != null) return respond(CompletableFuture.failedFuture(pastDate));
        if (platformId != null) {
            return respond(catalogueService.getPartnerRoom(new Ref(platformId, roomId), checkIn, checkOut, adults, children, rooms));
        }
        return respond(catalogueService.getRoom(roomId, checkIn, checkOut));
    }

    /** M2-67: check-in must be today or later in property time; null when the date is allowed. */
    private SearchApiException pastCheckIn(LocalDate checkIn) {
        if (checkIn != null && checkIn.isBefore(LocalDate.now(clock.withZone(SearchCriteria.PROPERTY_ZONE)))) {
            return new SearchApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR",
                    "checkIn can't be in the past", false);
        }
        return null;
    }

    private static <T> CompletionStage<ResponseEntity<?>> respond(CompletionStage<T> result) {
        return result.handle((data, failure) -> {
            if (failure != null) {
                Throwable cause = failure;
                while (cause.getCause() != null && (cause instanceof java.util.concurrent.CompletionException
                        || cause instanceof java.util.concurrent.ExecutionException)) {
                    cause = cause.getCause();
                }
                if (cause instanceof SearchApiException apiException) {
                    return ResponseEntity.status(apiException.status()).body(new ApiErrorEnvelope(new ApiError(
                            apiException.code(), apiException.getMessage(), apiException.retryable())));
                }
                return ResponseEntity.internalServerError().body(new ApiErrorEnvelope(new ApiError(
                        "INTERNAL_ERROR", "The catalogue request could not be completed.", false)));
            }
            return ResponseEntity.ok(new ApiEnvelope<>(data));
        });
    }
}
