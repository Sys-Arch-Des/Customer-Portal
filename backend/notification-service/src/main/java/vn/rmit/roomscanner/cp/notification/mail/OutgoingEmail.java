package vn.rmit.roomscanner.cp.notification.mail;

import java.util.UUID;

// {@code id} is the notification ID. It stays the same on every retry.
public record OutgoingEmail(UUID id, String to, String subject, String text) {
}
