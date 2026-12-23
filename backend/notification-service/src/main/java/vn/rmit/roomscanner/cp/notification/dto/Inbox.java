package vn.rmit.roomscanner.cp.notification.dto;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

public final class Inbox {
    private Inbox() {
    }

    // {@code type} is the template code; {@code sourceId} is the booking ID when {@code sourceType} is BOOKING.
    public record Item(UUID notificationId, String type, String sourceType, String sourceId, String title,
                       String message, boolean isRead, Instant createdAt) {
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
