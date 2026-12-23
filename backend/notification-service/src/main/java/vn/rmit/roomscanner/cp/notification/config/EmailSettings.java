package vn.rmit.roomscanner.cp.notification.config;

import java.time.Duration;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

// {@code retryDelays} holds one wait per retry, so its size is the number of retries.
@ConfigurationProperties("cp.notification.email")
public record EmailSettings(String from, String resendApiKey, String resendUrl, List<Duration> retryDelays) {
}
