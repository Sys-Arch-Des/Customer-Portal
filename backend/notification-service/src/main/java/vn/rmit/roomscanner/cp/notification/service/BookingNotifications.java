package vn.rmit.roomscanner.cp.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import vn.rmit.roomscanner.cp.notification.domain.NewNotification;
import vn.rmit.roomscanner.cp.notification.domain.SourceType;
import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.BookingDetails;
import vn.rmit.roomscanner.cp.notification.repository.NotificationRepository;

@Service
public class BookingNotifications {
    private static final Logger log = LoggerFactory.getLogger(BookingNotifications.class);

    private final NotificationRepository notifications;

    public BookingNotifications(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    // PP approved the booking: one in-app notification and one email that is sent later.
    @Transactional
    public void confirmed(BookingDetails booking) {
        store(booking, TemplateCode.BOOKING_CONFIRMED, null);
        if (booking.customerEmail() == null || booking.customerEmail().isBlank()) {
            log.warn("Booking {} has no customer email; the confirmation is shown in the app only", booking.bookingId());
            return;
        }
        store(booking, TemplateCode.BOOKING_CONFIRMED_EMAIL, booking.customerEmail());
    }

    //The booking was cancelled: in-app only, no email (CP-PBI-053-AC02).
    @Transactional
    public void cancelled(BookingDetails booking) {
        store(booking, TemplateCode.BOOKING_CANCELLED, null);
    }

    private void store(BookingDetails booking, TemplateCode template, String recipient) {
        boolean created = notifications.insert(new NewNotification(booking.customerId(), template, SourceType.BOOKING,
                booking.bookingId(), booking.templateValues(), recipient));
        log.info("Notification {} for booking {}: {}", template, booking.bookingId(),
                created ? "stored" : "skipped, already stored or template disabled");
    }
}
