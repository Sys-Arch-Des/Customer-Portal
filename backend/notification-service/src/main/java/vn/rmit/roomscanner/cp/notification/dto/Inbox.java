package vn.rmit.roomscanner.cp.notification.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonInclude;

public final class Inbox {
    private Inbox() {
    }

    // {@code type} is the template code; {@code sourceId} is the booking ID when {@code sourceType} is BOOKING.
    // Only a stay suggestion has the fields after createdAt. Other notifications leave them out.
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Item(UUID notificationId, String type, String sourceType, String sourceId, String title,
                       String message, boolean isRead, Instant createdAt, UUID eventId, UUID favoriteId,
                       EventSuggestions.Event event, List<EventSuggestions.Provider> suggestedProviders,
                       String searchLink) {
    }

    public record Page(List<Item> items, String nextCursor) {
    }

    public record Envelope<T>(T data) {
    }

    public record ApiError(String code, String message, boolean retryable) {
    }

    public record ErrorEnvelope(ApiError error) {
    }
}
