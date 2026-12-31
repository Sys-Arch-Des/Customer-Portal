package vn.rmit.roomscanner.cp.notification.service;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.rmit.roomscanner.cp.notification.domain.NewNotification;
import vn.rmit.roomscanner.cp.notification.domain.NotificationStored;
import vn.rmit.roomscanner.cp.notification.domain.SourceType;
import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.repository.NotificationRepository;

/*Turns a booking outcome into notifications (CP-MONEY-S01, CP-MONEY-M02). Safe to call again for the same
 * booking: a notification that already exists is left as it is and is not pushed again.
 */
@Service
public class BookingNotifications {

    private static final Logger log = LoggerFactory.getLogger(BookingNotifications.class);

    private final NotificationRepository notifications;
    private final ApplicationEventPublisher events;

    public BookingNotifications(NotificationRepository notifications, ApplicationEventPublisher events) {
        this.notifications = notifications;
        this.events = events;
    }

    // The booking is confirmed: one in-app notification and one email that is sent later.
    @Transactional
    public void confirmed(BookingDetails booking) {
        storeInApp(booking, TemplateCode.BOOKING_CONFIRMED);
        store(booking, TemplateCode.BOOKING_CONFIRMED_EMAIL);
    }

    // The booking was cancelled: in-app only, no email (CP-PBI-053-AC02).
    @Transactional
    public void cancelled(BookingDetails booking) {
        notifications.withdrawEmails(booking.bookingId());
        storeInApp(booking, TemplateCode.BOOKING_CANCELLED);
    }

    // The return payment of a cancelled booking reached an outcome: in-app only, one per outcome (dedup key).
    @Transactional
    public void returnOutcome(BookingDetails booking, TemplateCode template) {
        storeInApp(booking, template);
    }

    private void storeInApp(BookingDetails booking, TemplateCode template) {
        store(booking, template)
                .ifPresent(id -> events.publishEvent(new NotificationStored(booking.customerId(), id)));
    }

    private Optional<UUID> store(BookingDetails booking, TemplateCode template) {
        Optional<UUID> id = notifications.insert(new NewNotification(booking.customerId(), template,
                SourceType.BOOKING, booking.bookingId(), booking.templateValues()));
        log.info("Notification {} for booking {}: {}", template, booking.bookingId(),
                id.isPresent() ? "stored" : "skipped, already stored or template disabled");
        return id;
    }
}