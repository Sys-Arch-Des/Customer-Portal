package vn.rmit.roomscanner.cp.search.controller;

import java.time.LocalDate;
import java.util.concurrent.CompletionStage;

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
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderPage;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderRooms;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.RoomDetail;
import vn.rmit.roomscanner.cp.search.dto.SearchCriteria;
import vn.rmit.roomscanner.cp.search.service.SearchApiException;
import vn.rmit.roomscanner.cp.search.service.SearchCatalogueService;

/** Public customer catalogue routes HTTP-15 through HTTP-17. */
@Validated
@RestController
@RequestMapping("/api/v1")
public class SearchCatalogueController {

    private final SearchCatalogueService catalogueService;

    public SearchCatalogueController(SearchCatalogueService catalogueService) {
        this.catalogueService = catalogueService;
    }

    @GetMapping("/providers")
    public CompletionStage<ResponseEntity<?>> searchProviders(
            @Validated(SearchCriteria.ProviderSearch.class) @ModelAttribute SearchCriteria criteria,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "10") Integer limit) {
        return respond(catalogueService.searchProviders(criteria, cursor, limit));
    }

    @GetMapping("/providers/{providerId}/rooms")
    public CompletionStage<ResponseEntity<?>> listProviderRooms(@PathVariable String providerId,
            @Valid @ModelAttribute SearchCriteria criteria) {
        return respond(catalogueService.listProviderRooms(providerId, criteria));
    }

    @GetMapping("/rooms/{roomId}")
    public CompletionStage<ResponseEntity<?>> getRoom(@PathVariable String roomId,
            @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkIn,
            @RequestParam @NotNull @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate checkOut) {
        if (!checkOut.isAfter(checkIn)) {
            return respond(java.util.concurrent.CompletableFuture.failedFuture(
                    new SearchApiException(org.springframework.http.HttpStatus.UNPROCESSABLE_ENTITY,
                            "VALIDATION_ERROR", "checkOut must be after checkIn", false)));
        }
        return respond(catalogueService.getRoom(roomId, checkIn, checkOut));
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
