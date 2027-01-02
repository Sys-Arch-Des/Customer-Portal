package vn.rmit.roomscanner.cp.notification.service;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.notification.domain.InboxCursor;
import vn.rmit.roomscanner.cp.notification.domain.NotificationException;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestions;
import vn.rmit.roomscanner.cp.notification.dto.Inbox;
import vn.rmit.roomscanner.cp.notification.repository.InboxRepository;
import vn.rmit.roomscanner.cp.notification.repository.InboxRepository.Entry;

@Service
public class InboxService {
    private static final int MAX_LIMIT = 50;

    private final InboxRepository inbox;

    public InboxService(InboxRepository inbox) {
        this.inbox = inbox;
    }

    public Inbox.Page list(UUID customerId, String cursor, int limit) {
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new NotificationException(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR",
                    "limit must be between 1 and " + MAX_LIMIT + ".");
        }
        InboxCursor after = cursor == null || cursor.isBlank() ? null : InboxCursor.decode(cursor);

        // One extra row tells whether there is a next page.
        List<Entry> rows = inbox.page(customerId, after, limit + 1);
        List<Entry> page = rows.subList(0, Math.min(limit, rows.size()));
        String next = null;
        if (rows.size() > limit) {
            Entry last = page.get(limit - 1);
            next = new InboxCursor(last.createdAt(), last.id()).encode();
        }
        return new Inbox.Page(page.stream().map(InboxService::item).toList(), next);
    }

    public Inbox.Item find(UUID customerId, UUID notificationId) {
        return found(inbox.find(customerId, notificationId));
    }

    // Another customer's notification looks the same as a missing one.
    public Inbox.Item markRead(UUID customerId, UUID notificationId) {
        return found(inbox.markRead(customerId, notificationId));
    }

    private static Inbox.Item found(Optional<Entry> entry) {
        return entry.map(InboxService::item)
                .orElseThrow(() -> new NotificationException(HttpStatus.NOT_FOUND, "NOTIFICATION_NOT_FOUND",
                        "This notification does not exist."));
    }

    private static Inbox.Item item(Entry entry) {
        EventSuggestions extra = entry.suggestions();
        return new Inbox.Item(entry.id(), entry.templateCode(), entry.sourceType(), entry.sourceId(),
                TemplateText.render(entry.titleTemplate(), entry.values()),
                TemplateText.render(entry.messageTemplate(), entry.values()), entry.read(), entry.createdAt(),
                extra.eventId(), extra.favoriteId(), extra.event(), extra.suggestedProviders(), extra.searchLink());
    }
}
