package vn.rmit.roomscanner.cp.notification.service;

import java.time.Instant;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.rmit.roomscanner.cp.notification.domain.NewNotification;
import vn.rmit.roomscanner.cp.notification.domain.NotificationStored;
import vn.rmit.roomscanner.cp.notification.domain.SourceType;
import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.EventSuggestionsReady;
import vn.rmit.roomscanner.cp.notification.repository.NotificationRepository;

// Shows stay suggestions for a favourite event in the app (CP-EVENT-M03). One notification per favourite.
@Service
public class EventNotifications {
    private static final Logger log = LoggerFactory.getLogger(EventNotifications.class);

    private final NotificationRepository notifications;
    private final ApplicationEventPublisher events;

    public EventNotifications(NotificationRepository notifications, ApplicationEventPublisher events) {
        this.notifications = notifications;
        this.events = events;
    }

    // A repeated event finds the stored notification and is not pushed again. A message can arrive late, and an event
    // that has ended gets no new suggestion (D13).
    @Transactional
    public void suggest(EventSuggestionsReady ready) {
        if (Instant.now().isAfter(ready.endsAt())) {
            log.info("Notification EVENT_SUGGESTIONS for favourite {}: skipped, the event has ended",
                    ready.favoriteId());
            return;
        } {
        notifications.insert(new NewNotification(ready.customerId(), TemplateCode.EVENT_SUGGESTIONS,
                SourceType.EVENT, ready.favoriteId().toString(), ready.templateValues(), ready.details()))
                .ifPresentOrElse(id -> {
                    log.info("Notification EVENT_SUGGESTIONS for favourite {}: stored", ready.favoriteId());
                    events.publishEvent(new NotificationStored(ready.customerId(), id));
                }, () -> log.info("Notification EVENT_SUGGESTIONS for favourite {}: skipped, already stored or "
                        + "template disabled", ready.favoriteId()));
        }
    }
}
