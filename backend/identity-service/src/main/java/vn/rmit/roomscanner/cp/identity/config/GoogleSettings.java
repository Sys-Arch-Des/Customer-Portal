package vn.rmit.roomscanner.cp.identity.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cp.identity.google")
public record GoogleSettings(
        String clientId,
        String clientSecret,
        String redirectUri,
        Duration registrationTtl) {

    public boolean configured() {
        return clientId != null && !clientId.isBlank()
                && clientSecret != null && !clientSecret.isBlank();
    }
}