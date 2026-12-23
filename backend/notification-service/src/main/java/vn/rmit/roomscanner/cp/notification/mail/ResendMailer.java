package vn.rmit.roomscanner.cp.notification.mail;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import vn.rmit.roomscanner.cp.notification.config.EmailSettings;

/*
 * Staging and production (contract §8.14, D15). The Idempotency-Key lets Resend drop a repeated request, for
 * example when CP stopped after Resend accepted the email but before CP recorded it.
 */
@Component
@ConditionalOnProperty(prefix = "cp.notification.email", name = "provider", havingValue = "resend")
public class ResendMailer implements Mailer  {
    private final EmailSettings settings;
    private final RestClient client;

    public ResendMailer(EmailSettings settings) {
        if (settings.resendApiKey() == null || settings.resendApiKey().isBlank()) {
            throw new IllegalStateException("MAIL_PROVIDER is resend but RESEND_API_KEY is not set");
        }
        this.settings = settings;
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(3));
        timeouts.setReadTimeout(Duration.ofSeconds(5));
        this.client = RestClient.builder().baseUrl(settings.resendUrl()).requestFactory(timeouts).build();
    }

    @Override
    public void send(OutgoingEmail email) {
        try {
            client.post()
                    .uri("/emails")
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + settings.resendApiKey())
                    .header("Idempotency-Key", "notification-" + email.id())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("from", settings.from(), "to", List.of(email.to()), "subject", email.subject(),
                            "text", email.text()))
                    .retrieve()
                    .toBodilessEntity();
        } catch (RestClientResponseException e) {
            int status = e.getStatusCode().value();
            boolean temporary = status == 408 || status == 409 || status == 429 || status >= 500;
            throw new MailFailure("Resend HTTP " + status, temporary);
        } catch (RestClientException e) {
            throw new MailFailure("Resend unreachable", true);
        }
    }
}
