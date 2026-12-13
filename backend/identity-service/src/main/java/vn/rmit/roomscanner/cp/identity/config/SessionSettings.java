package vn.rmit.roomscanner.cp.identity.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "cp.identity")
public record SessionSettings(Session session, Lockout lockout) {
    public record Session(String jweKeyBase64, Duration accessTtl, Duration refreshTtl) {
    }

    public record Lockout(int maxFailures, Duration window, Duration duration) {
    }
}