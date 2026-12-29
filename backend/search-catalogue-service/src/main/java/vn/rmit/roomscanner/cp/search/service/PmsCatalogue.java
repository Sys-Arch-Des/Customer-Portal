package vn.rmit.roomscanner.cp.search.service;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Listing;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Page;
import vn.rmit.roomscanner.cp.search.dto.PmsRooms.Ref;
import vn.rmit.roomscanner.cp.search.dto.SearchCriteria;
import vn.rmit.roomscanner.cp.search.messaging.PmsClient;

@Service
public class PmsCatalogue {
    private static final Set<String> LOCAL = Set.of("platform-13", "platform-14", "pms");
    private final Optional<PmsClient> client;
    private final ObjectMapper mapper;

    public PmsCatalogue(Optional<PmsClient> client, ObjectMapper mapper) {
        this.client = client;
        this.mapper = mapper;
    }

    public record Matches(List<Listing> rooms, String cursor, boolean unavailable) {
        static final Matches EMPTY = new Matches(List.of(), null, false);
        static final Matches UNAVAILABLE = new Matches(List.of(), null, true);
    }

    static String cityCode(String country, String city) {
        String name = Normalizer.normalize(city.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replace('đ', 'd').replaceAll("[\\p{M}\\s_-]", "");
        return switch (country.toUpperCase(Locale.ROOT) + ":" + name) {
            case "VN:danang", "VN:vndanang", "VN:dad" -> "vn-da-nang";
            case "TH:bangkok", "TH:thbangkok", "TH:bkk" -> "th-bangkok";
            default -> null;
        };
    }

    public CompletionStage<Matches> search(SearchCriteria criteria, String cursor, int limit) {
        String city = cityCode(criteria.country(), criteria.city());
        if (city == null || client.isEmpty()) return CompletableFuture.completedFuture(Matches.EMPTY);
        var payload = stay(criteria.checkIn(), criteria.checkOut(), criteria.adultsOrDefault(),
                criteria.children() == null ? 0 : criteria.children(), criteria.rooms() == null ? 1 : criteria.rooms());
        payload.put("cityCode", city);
        payload.put("country", criteria.country().toUpperCase(Locale.ROOT));
        payload.put("limit", limit);
        if (cursor != null) payload.put("cursor", cursor);
        return client.get().request("pms.rooms.search", payload).thenApply(reply -> {
            Page page = mapper.convertValue(reply.path("data"), Page.class);
            if (page == null || page.items() == null) return Matches.UNAVAILABLE;
            var rooms = new LinkedHashMap<Ref, Listing>();
            for (Listing item : page.items()) {
                if (valid(item) && city.equals(item.cityCode()) && criteria.country().equalsIgnoreCase(item.country())
                        && matchesFilters(item, criteria)) rooms.putIfAbsent(item.room(), item);
            }
            return new Matches(List.copyOf(rooms.values()), page.nextCursor(),
                    page.unavailableSourcePlatformIds() != null && !page.unavailableSourcePlatformIds().isEmpty());
        }).exceptionally(error -> Matches.UNAVAILABLE);
    }

    public CompletionStage<Listing> get(Ref room, LocalDate in, LocalDate out, int adults, int children, int rooms) {
        if (!partner(room)) return CompletableFuture.failedFuture(notFound());
        if (adults < 1 || children < 0 || rooms < 1 || rooms > (long) adults + children) {
            return CompletableFuture.failedFuture(new SearchApiException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "VALIDATION_ERROR", "Invalid guest or room count.", false));
        }
        if (client.isEmpty()) return CompletableFuture.failedFuture(unavailable());
        var payload = stay(in, out, adults, children, rooms);
        payload.put("room", room);
        return client.get().request("pms.rooms.get", payload).handle((reply, failure) -> {
            if (failure != null || reply == null) throw unavailable();
            if ("ROOM_NOT_FOUND".equals(reply.path("error").path("code").textValue())) throw notFound();
            try {
                Listing item = mapper.convertValue(reply.path("data"), Listing.class);
                if (!valid(item) || !room.equals(item.room())) throw unavailable();
                return item;
            } catch (IllegalArgumentException ex) {
                throw unavailable();
            }
        });
    }

    private static boolean partner(Ref ref) {
        return ref != null && ref.platformId() != null && !ref.platformId().isBlank()
                && ref.platformId().equals(ref.platformId().strip())
                && !LOCAL.contains(ref.platformId().toLowerCase(Locale.ROOT))
                && ref.entityId() != null && !ref.entityId().isBlank();
    }

    private static boolean valid(Listing item) {
        return item != null && partner(item.room()) && partner(item.provider()) && partner(item.branch())
                && item.room().platformId().equals(item.provider().platformId())
                && item.room().platformId().equals(item.branch().platformId())
                && item.roomName() != null && item.providerName() != null && item.roomType() != null
                && item.capacity() > 0 && item.availableQuantity() >= 0;
    }

    private static boolean matchesFilters(Listing item, SearchCriteria c) {
        int quantity = c.rooms() == null ? 1 : c.rooms();
        return item.availableQuantity() >= quantity
                && (long) item.capacity() * quantity >= (long) c.adultsOrDefault() + (c.children() == null ? 0 : c.children())
                && (c.categories() == null || c.categories().isEmpty()) // PMS has no provider category.
                && (c.q() == null || item.providerName().toLowerCase(Locale.ROOT).contains(c.q().toLowerCase(Locale.ROOT)))
                && (c.roomTypes() == null || c.roomTypes().isEmpty() || c.roomTypes().contains(item.roomType()))
                && (c.amenities() == null || c.amenities().isEmpty()
                    || item.amenities() != null && item.amenities().containsAll(c.amenities()));
    }

    private static Map<String, Object> stay(LocalDate in, LocalDate out, int adults, int children, int rooms) {
        return new HashMap<>(Map.of("checkIn", in.toString(), "checkOut", out.toString(),
                "adults", adults, "children", children, "quantity", rooms));
    }

    private static SearchApiException notFound() {
        return new SearchApiException(HttpStatus.NOT_FOUND, "ROOM_NOT_FOUND", "Room not found.", false);
    }

    private static SearchApiException unavailable() {
        return new SearchApiException(HttpStatus.SERVICE_UNAVAILABLE, "PMS_UNAVAILABLE",
                "Partner room details are temporarily unavailable.", true);
    }
}
