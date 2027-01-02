package vn.rmit.roomscanner.cp.search.service;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.messaging.KafkaOperations;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestOutcome;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderPage;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderRooms;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.ProviderSummary;
import vn.rmit.roomscanner.cp.search.dto.CatalogueResponses.RoomDetail;
import vn.rmit.roomscanner.cp.search.dto.PartnerPayloads.ProviderRoomsRequest;
import vn.rmit.roomscanner.cp.search.dto.PartnerPayloads.ProviderSearchRequest;
import vn.rmit.roomscanner.cp.search.dto.PartnerPayloads.RoomDetailsRequest;
import vn.rmit.roomscanner.cp.search.dto.PartnerPayloads.SearchCriteriaPayload;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Listing;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Ref;
import vn.rmit.roomscanner.cp.search.dto.SearchCriteria;

/** HTTP-15 combines PP-01 and PMS. HTTP-16 is local. HTTP-17 selects one source by platform. */
@Service
public class SearchCatalogueService {

    private static final int DEFAULT_LIMIT = 10;
    private static final int MAX_LIMIT = 50;

    private final RequestReplyClient requestReplyClient;
    private final PmsCatalogue pms;

    public SearchCatalogueService(RequestReplyClient requestReplyClient, PmsCatalogue pms) {
        this.pms = pms;
        this.requestReplyClient = requestReplyClient;
    }

    public record SearchPage(List<ProviderSummary> items, String nextCursor, List<Listing> partnerRooms,
                             String partnerNextCursor, boolean partnersUnavailable) {}

    /** Fetch both on the first page. Later requests advance only sources with a remaining cursor. */
    public CompletionStage<SearchPage> search(SearchCriteria criteria, String cursor, String partnerCursor, int limit) {
        if (limit < 1 || limit > MAX_LIMIT) throw validation("limit must be between 1 and 50");
        var providers = cursor == null && partnerCursor != null
                ? CompletableFuture.completedFuture(new ProviderPage(List.of(), null))
                : searchProviders(criteria, cursor, limit);
        var partners = partnerCursor == null && cursor != null
                ? CompletableFuture.completedFuture(PmsCatalogue.Matches.EMPTY)
                : pms.search(criteria, partnerCursor, limit);
        return providers.thenCombine(partners, (page, matches) -> new SearchPage(page.items(), page.nextCursor(),
                matches.rooms(), matches.cursor(), matches.unavailable()));
    }

    public CompletionStage<ProviderPage> searchProviders(SearchCriteria criteria, String cursor, Integer limit) {
        int pageSize = limit == null ? DEFAULT_LIMIT : limit;
        if (pageSize < 1 || pageSize > MAX_LIMIT) {
            throw validation("limit must be between 1 and 50");
        }
        ProviderSearchRequest request = ProviderSearchRequest.from(criteria, cursor, pageSize);
        String partitionKey = criteria.country() + ":" + criteria.city();
        return requestReplyClient.request(KafkaOperations.PP_01_SEARCH_PROVIDERS, partitionKey, request,
                ProviderPage.class).thenApply(outcome -> requireData(outcome, "Search"))
                .thenApply(page -> {
                    if (page.items() == null) {
                        throw invalidPartnerResponse("PP-01 reply is missing items");
                    }
                    return page;
                });
    }

    public CompletionStage<ProviderRooms> listProviderRooms(String providerId, SearchCriteria criteria) {
        ProviderRoomsRequest request = new ProviderRoomsRequest(providerId, SearchCriteriaPayload.from(criteria));
        return requestReplyClient.request(KafkaOperations.PP_02_LIST_ROOMS, providerId, request, ProviderRooms.class)
                .thenApply(outcome -> requireData(outcome, "Room listing"))
                .thenApply(result -> {
                    if (result.provider() == null || result.rooms() == null) {
                        throw invalidPartnerResponse("PP-02 reply is missing provider or rooms");
                    }
                    return result;
                });
    }

    public CompletionStage<Listing> getPartnerRoom(Ref room, LocalDate checkIn, LocalDate checkOut,
                                                     int adults, int children, int rooms) {
        return pms.get(room, checkIn, checkOut, adults, children, rooms);
    }

    public CompletionStage<RoomDetail> getRoom(String roomId, java.time.LocalDate checkIn,
                                                java.time.LocalDate checkOut) {
        RoomDetailsRequest request = new RoomDetailsRequest(roomId, checkIn, checkOut);
        return requestReplyClient.request(KafkaOperations.PP_03_GET_ROOM, roomId, request, RoomDetail.class)
                .thenApply(outcome -> requireData(outcome, "Room details"))
                .thenApply(result -> {
                    if (result.roomId() == null) {
                        throw invalidPartnerResponse("PP-03 reply is missing roomId");
                    }
                    if (result.availableQuantity() == null) {
                        throw invalidPartnerResponse("PP-03 reply is missing availableQuantity");
                    }
                    return result;
                });
    }

    private static <T> T requireData(RequestOutcome<T> outcome, String operationName) {
        if (outcome instanceof RequestOutcome.Success<T> success) {
            if (success.data() == null) {
                throw invalidPartnerResponse(operationName + " reply did not contain data");
            }
            return success.data();
        }
        if (outcome instanceof RequestOutcome.ErrorReply<T> errorReply) {
            var error = errorReply.error();
            if (error.retryable() || "TEMPORARILY_UNAVAILABLE".equals(error.code())
                    || "SEARCH_TEMPORARILY_UNAVAILABLE".equals(error.code())) {
                throw unavailable(error.message());
            }
            if ("VALIDATION_ERROR".equals(error.code())) {
                throw validation(error.message());
            }
            if ("PROVIDER_NOT_FOUND".equals(error.code()) || "ROOM_NOT_FOUND".equals(error.code())) {
                throw new SearchApiException(HttpStatus.NOT_FOUND, error.code(), error.message(), false);
            }
            throw new SearchApiException(HttpStatus.BAD_GATEWAY, error.code(), error.message(), false);
        }
        RequestOutcome.Unknown<T> unknown = (RequestOutcome.Unknown<T>) outcome;
        throw unavailable(operationName + " is temporarily unavailable; no partner reply was received after "
                + unknown.attemptsSent() + " attempts.");
    }

    private static SearchApiException validation(String message) {
        return new SearchApiException(HttpStatus.UNPROCESSABLE_ENTITY, "VALIDATION_ERROR", message, false);
    }

    private static SearchApiException unavailable(String message) {
        return new SearchApiException(HttpStatus.SERVICE_UNAVAILABLE, "SEARCH_TEMPORARILY_UNAVAILABLE",
                message, true);
    }

    private static SearchApiException invalidPartnerResponse(String message) {
        return new SearchApiException(HttpStatus.BAD_GATEWAY, "INVALID_PARTNER_RESPONSE", message, false);
    }
}
