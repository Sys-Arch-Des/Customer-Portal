package vn.rmit.roomscanner.cp.identity.mail;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;

@Component
@ConditionalOnProperty(prefix = "cp.identity.mail", name = "provider", havingValue = "smtp", matchIfMissing = true)
public class SmtpActivationMailer implements ActivationMailer {
    private static final Logger log = LoggerFactory.getLogger(SmtpActivationMailer.class);

    private final JavaMailSender sender;
    private final String from;

    public SmtpActivationMailer(JavaMailSender sender, IdentitySettings settings) {
        this.sender = sender;
        this.from = settings.mail().from();
    }

    @Override
    public boolean sendActivation(String toEmail, String activationLink, UUID tokenId) {
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            helper.setFrom(from);
            helper.setTo(toEmail);
            helper.setSubject(ActivationEmail.SUBJECT);
            helper.setText(ActivationEmail.text(activationLink), ActivationEmail.html(activationLink));
            sender.send(message);
            return true;
        } catch (MessagingException | MailException e) {
            log.warn("Activation email failed: {}", e.getClass().getSimpleName());   // never the link
            return false;
        }
    }
}