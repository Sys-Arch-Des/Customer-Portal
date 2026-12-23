package vn.rmit.roomscanner.cp.notification.domain;
import java.util.UUID;

// Published inside the transaction that stores an in-app notification.
public record NotificationStored(UUID customerId, UUID notificationId) {
}