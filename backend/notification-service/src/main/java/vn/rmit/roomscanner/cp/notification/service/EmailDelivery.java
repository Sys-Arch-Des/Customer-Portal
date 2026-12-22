package vn.rmit.roomscanner.cp.notification.service;

import java.time.Duration;
import java.util.List;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.notification.config.EmailSettings;
import vn.rmit.roomscanner.cp.notification.mail.CustomerContacts;
import vn.rmit.roomscanner.cp.notification.mail.MailFailure;
import vn.rmit.roomscanner.cp.notification.mail.Mailer;
import vn.rmit.roomscanner.cp.notification.mail.OutgoingEmail;
import vn.rmit.roomscanner.cp.notification.repository.EmailRepository;
import vn.rmit.roomscanner.cp.notification.repository.EmailRepository.DueEmail;

/* Sends stored emails in the background, apart from the transaction that stored them. A failed email is retried
 * up to three times (contract §8.14) and never changes the booking, which belongs to another service.
 */
@Service
public class EmailDelivery {

    private static final Logger log = LoggerFactory.getLogger(EmailDelivery.class);

    // Longer than all timeouts of one attempt, so two workers do not send one email at the same time.
    private static final Duration LEASE = Duration.ofMinutes(1);
    private static final int BATCH = 50;

    private final EmailRepository emails;
    private final CustomerContacts contacts;
    private final Mailer mailer;
    private final List<Duration> retryDelays;

    public EmailDelivery(EmailRepository emails, CustomerContacts contacts, Mailer mailer, EmailSettings settings) {
        this.emails = emails;
        this.contacts = contacts;
        this.mailer = mailer;
        this.retryDelays = settings.retryDelays();
    }

    @Scheduled(initialDelayString = "${cp.notification.email.check-interval}",
            fixedDelayString = "${cp.notification.email.check-interval}")
    public void sendDue() {
        for (int i = 0; i < BATCH; i++) {
            Optional<DueEmail> due = emails.claim(LEASE);
            if (due.isEmpty()) {
                return;
            }
            send(due.get());
        }
    }

    private void send(DueEmail due) {
        try {
            mailer.send(new OutgoingEmail(due.id(), contacts.emailOf(due.customerId()),
                    TemplateText.render(due.subjectTemplate(), due.values()),
                    TemplateText.render(due.bodyTemplate(), due.values())));
        } catch (MailFailure e) {
            if (e.temporary() && due.attempt() <= retryDelays.size()) {
                emails.retryAfter(due.id(), retryDelays.get(due.attempt() - 1), e.getMessage());
                log.warn("Email {} attempt {} failed, will retry: {}", due.id(), due.attempt(), e.getMessage());
            } else {
                emails.failed(due.id(), e.getMessage());
                log.error("Email {} failed after {} attempts: {}", due.id(), due.attempt(), e.getMessage());
            }
            return;
        }
        emails.sent(due.id());
        log.info("Email {} sent on attempt {}", due.id(), due.attempt());
    }
}