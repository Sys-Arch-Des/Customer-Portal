package vn.rmit.roomscanner.cp.notification.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.notification.domain.NewNotification;
import vn.rmit.roomscanner.cp.notification.domain.SourceType;
import vn.rmit.roomscanner.cp.notification.domain.TemplateCode;
import vn.rmit.roomscanner.cp.notification.dto.MembershipStatusChanged;
import vn.rmit.roomscanner.cp.notification.repository.NotificationRepository;

//Queues the Premium emails (CP-SUB-S02). A repeated event finds the stored email and adds nothing.
@Service
public class MembershipNotifications {
    private static final Logger log = LoggerFactory.getLogger(MembershipNotifications.class);

    private final NotificationRepository notifications;

    public MembershipNotifications(NotificationRepository notifications) {
        this.notifications = notifications;
    }

    public void apply(MembershipStatusChanged event) {
        TemplateCode template;
        switch (event.status()) {
            case "ACTIVE" -> template = TemplateCode.MEMBERSHIP_ACTIVATED_EMAIL;
            case "EXPIRED" -> template = TemplateCode.MEMBERSHIP_EXPIRED_EMAIL;
            default -> {
                log.warn("Membership {} has status {}, which Notification does not handle", event.subscriptionId(),
                        event.status());
                return;
            }
        }
        boolean stored = notifications.insert(new NewNotification(event.customerId(), template,
                SourceType.MEMBERSHIP, event.subscriptionId().toString(), event.templateValues())).isPresent();
        log.info("Notification {} for membership {}: {}", template, event.subscriptionId(),
                stored ? "stored" : "skipped, already stored or template disabled");
    }
}
