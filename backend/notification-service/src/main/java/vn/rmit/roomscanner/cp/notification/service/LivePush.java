package vn.rmit.roomscanner.cp.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import vn.rmit.roomscanner.cp.notification.domain.NotificationStored;

/* Pushes a stored notification to the customer's open pages (contract §8.12). It runs after the commit, so a
 * client never hears about a notification that HTTP-14 does not return. A lost push loses nothing: the
 * notification stays in the inbox.
 */
@Component
public class LivePush {
    // Clients subscribe to {@code /user/queue/booking-updates}.
    static final String BOOKING_UPDATES = "/queue/booking-updates";

    private static final Logger log = LoggerFactory.getLogger(LivePush.class);

    private final InboxService inbox;
    private final SimpMessagingTemplate stomp;

    public LivePush(InboxService inbox, SimpMessagingTemplate stomp) {
        this.inbox = inbox;
        this.stomp = stomp;
    }

    @TransactionalEventListener
    public void push(NotificationStored stored) {
        try {
            stomp.convertAndSendToUser(stored.customerId().toString(), BOOKING_UPDATES,
                    inbox.find(stored.customerId(), stored.notificationId()));
        } catch (RuntimeException e) {
            log.warn("Notification {} was stored but not pushed: {}", stored.notificationId(), e.getMessage());
        }
    }
}
