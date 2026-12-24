package vn.rmit.roomscanner.cp.notification.mail;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;

import vn.rmit.roomscanner.cp.notification.config.EmailSettings;

@Component
@ConditionalOnProperty(prefix = "cp.notification.email", name = "provider", havingValue = "smtp", matchIfMissing = true)
public class SmtpMailer implements Mailer{
    private final JavaMailSender sender;
    private final String from;

    public SmtpMailer(JavaMailSender sender, EmailSettings settings) {
        this.sender = sender;
        this.from = settings.from();
    }

    @Override
    public void send(OutgoingEmail email) {
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");
            helper.setFrom(from);
            helper.setTo(email.to());
            helper.setSubject(email.subject());
            helper.setText(email.text());
            sender.send(message);
        } catch (MessagingException e) {
            throw new MailFailure("SMTP message is not valid", false); // for example a malformed address
        } catch (MailException e) {
            throw new MailFailure("SMTP " + e.getClass().getSimpleName(), true);
        }
    }
}
