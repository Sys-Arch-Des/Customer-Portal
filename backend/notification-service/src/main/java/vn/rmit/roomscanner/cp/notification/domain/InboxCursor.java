package vn.rmit.roomscanner.cp.notification.domain;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.UUID;

import org.springframework.http.HttpStatus;

//Position after the last notification of a page. Clients treat the encoded text as opaque.
public record InboxCursor(Instant createdAt, UUID notificationId) {
    public String encode() {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString((createdAt + "|" + notificationId).getBytes(StandardCharsets.UTF_8));
    }

    public static InboxCursor decode(String text) {
        try {
            String[] parts = new String(Base64.getUrlDecoder().decode(text), StandardCharsets.UTF_8).split("\\|", 2);
            return new InboxCursor(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (RuntimeException e) {
            throw new NotificationException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "The cursor is not valid.");
        }
    }
}
