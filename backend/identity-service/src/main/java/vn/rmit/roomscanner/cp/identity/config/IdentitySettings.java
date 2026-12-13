package vn.rmit.roomscanner.cp.identity.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cp.identity")
public record IdentitySettings (
    Duration activationTtl,
    Duration activationResendInterval,
    Duration pendingRouteTimeout,
    String activationLinkBaseUrl,
    String passportKeyV1,
    boolean passportEnabled,
    Mail mail) {
        public record Mail (String resendApiKey, String from, boolean logLinks) {
        }
    }
