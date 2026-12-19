package vn.rmit.roomscanner.cp.identity.service;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.mail.ActivationMailer;

@Component
public class ActivationEmailSender {
    private final ActivationMailer mailer;
    private final IdentitySettings settings;

    public ActivationEmailSender(ActivationMailer mailer, IdentitySettings settings) {
        this.mailer = mailer;
        this.settings = settings;
    }

    //Returns false when the email could not be sent; the account can ask for a new link later
    public boolean send(String email, ActivationTokens.Issued token) {
        String link = settings.activationLinkBaseUrl() + "?token=" + token.value();
        return mailer.sendActivation(email, link, token.tokenId());
    }
}
