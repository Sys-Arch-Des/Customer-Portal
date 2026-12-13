package vn.rmit.roomscanner.cp.identity.mail;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;

@Component
@ConditionalOnProperty(prefix = "cp.identity.mail", name = "provider", havingValue = "resend")
public class ResendActivationMailer implements ActivationMailer {
    private static final Logger log = LoggerFactory.getLogger(ResendActivationMailer.class);

    private final IdentitySettings.Mail settings;
    private final RestClient client;

    public ResendActivationMailer(IdentitySettings settings) {
        this.settings = settings.mail();
        if (this.settings.resendApiKey() == null || this.settings.resendApiKey().isBlank()) {
            throw new IllegalStateException("MAIL_PROVIDER is resend but RESEND_API_KEY is not set");
        }
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(3));
        timeouts.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder()
                .baseUrl("https://api.resend.com")
                .requestFactory(timeouts)
                .build();
    }

    @Override
    public boolean sendActivation(String toEmail, String activationLink, UUID tokenId) {
        try {
            client.post()
                    .uri("/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.resendApiKey())
                    .header("Idempotency-Key", "activation-" + tokenId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "from", settings.from(),
                            "to", List.of(toEmail),
                            "subject", ActivationEmail.SUBJECT,
                            "text", ActivationEmail.text(activationLink),
                            "html", ActivationEmail.html(activationLink)))
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            log.warn("Activation email failed: {}", e.getClass().getSimpleName());   // never the link
            return false;
        }
    }
}