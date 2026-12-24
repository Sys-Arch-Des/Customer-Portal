package vn.rmit.roomscanner.cp.payment.config;

import java.nio.file.Path;
import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code cp.payment.provider-accounts}: the provider account registry of contract §8.8 (M2-40).
 *
 * @param secretsDir   CP's secret store for provider app credentials, one file per account, mode 600
 *                     ({@code PROVIDER_ACCOUNT_SECRETS_DIR}). Empty: no RETURN_SOURCE can be loaded or used
 * @param importFile   Team 13's JSON hand-over file; when set, it is loaded on start
 * @param importOnly   exit after the import instead of serving (a one-off operator run)
 * @param operationLease how long one worker owns a PP-09 operation's Booking and PSP calls
 */
@ConfigurationProperties("cp.payment.provider-accounts")
public record ProviderAccountProperties(
        @DefaultValue("") String secretsDir,
        @DefaultValue("") String importFile,
        @DefaultValue("false") boolean importOnly,
        @DefaultValue("60s") Duration operationLease) {

    public boolean hasSecretsDir() {
        return !secretsDir.isBlank();
    }

    public Path secretsPath() {
        return Path.of(secretsDir);
    }
}
