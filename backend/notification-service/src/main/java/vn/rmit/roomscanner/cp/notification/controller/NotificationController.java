package vn.rmit.roomscanner.cp.notification.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.notification.domain.NotificationException;
import vn.rmit.roomscanner.cp.notification.dto.Inbox;
import vn.rmit.roomscanner.cp.notification.service.InboxService;

@RestController
@RequestMapping("/api/v1/notifications")
public class NotificationController {
    private final InboxService inbox;

    public NotificationController(InboxService inbox) {
        this.inbox = inbox;
    }

    @GetMapping
    public Inbox.Envelope<Inbox.Page> list(@RequestHeader HttpHeaders headers,
                                           @RequestParam(required = false) String cursor,
                                           @RequestParam(defaultValue = "10") int limit) {
        return new Inbox.Envelope<>(inbox.list(customer(headers), cursor, limit));
    }

    @PatchMapping("/{notificationId}/read")
    public Inbox.Envelope<Inbox.Item> markRead(@RequestHeader HttpHeaders headers,
                                               @PathVariable UUID notificationId) {
        return new Inbox.Envelope<>(inbox.markRead(customer(headers), notificationId));
    }

    /** The Gateway strips client identity headers and injects the verified JWE claims (M2-18). */
    private static UUID customer(HttpHeaders headers) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) {
            throw new NotificationException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
        if (!"CUSTOMER".equals(headers.getFirst("X-User-Role"))) {
            throw new NotificationException(HttpStatus.FORBIDDEN, "FORBIDDEN", "Only customers have notifications.");
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException e) {
            throw new NotificationException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
    }
}
