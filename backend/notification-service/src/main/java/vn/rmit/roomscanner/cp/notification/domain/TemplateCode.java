package vn.rmit.roomscanner.cp.notification.domain;

// Codes of the rows seeded in {@code notification_template}. The row decides the channel and the text.
public enum TemplateCode {
    BOOKING_CONFIRMED_EMAIL,
    BOOKING_CONFIRMED,
    BOOKING_CANCELLED,
    MEMBERSHIP_ACTIVATED_EMAIL,
    MEMBERSHIP_EXPIRED_EMAIL,
    EVENT_SUGGESTIONS
}