package vn.rmit.roomscanner.cp.identity.mail;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.HtmlUtils;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;

@Component
public class ResendActivationMailer implements ActivationMailer{
    private static final Logger log = LoggerFactory.getLogger(ResendActivationMailer.class);

    private final IdentitySettings.Mail settings;
    private final RestClient client;

    public ResendActivationMailer(IdentitySettings settings) {
        this.settings = settings.mail();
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
        if (settings.resendApiKey() == null || settings.resendApiKey().isBlank()) {
            if (settings.logLinks()) {
                log.info("RESEND_API_KEY not set. Local activation link: {}", activationLink);
            } else {
                log.warn("RESEND_API_KEY not set; activation email not sent");
            }
            return false;
        }
        try {
            client.post()
                    .uri("/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.resendApiKey())
                    .header("Idempotency-Key", "activation-" + tokenId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of(
                            "from", settings.from(),
                            "to", List.of(toEmail),
                            "subject", "Activate your RoomScanner account",
                            "text", "Open this link within 24 hours to activate your account: " + activationLink,
                            "html", "<p>Welcome to RoomScanner.</p><p><a href=\"" + HtmlUtils.htmlEscape(activationLink)
                                    + "\">Activate your account</a>. The link is valid for 24 hours.</p>"))
                    .retrieve()
                    .toBodilessEntity();
            return true;
        } catch (RestClientException e) {
            log.warn("Activation email failed: {}", e.getClass().getSimpleName());
            return false;
        }
    }
}
