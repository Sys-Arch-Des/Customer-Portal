package vn.rmit.roomscanner.cp.payment.service;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Optional;
import java.util.regex.Pattern;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.payment.config.ProviderAccountProperties;
import vn.rmit.roomscanner.cp.payment.psp.PspAdapter.SourceCredentials;
import vn.rmit.roomscanner.cp.payment.repository.ProviderAccountRepository.Key;

/**
 * CP's secret store for provider app credentials (contract §8.8): one file per account in
 * {@code cp.payment.provider-accounts.secrets-dir}, mode 600, holding {@code clientId} and {@code clientSecret}.
 * {@code payment_db} keeps only the file name ({@code secret_ref}). Nothing here logs a secret.
 */
@Component
public class ProviderSecrets {

    private static final Pattern SAFE_NAME = Pattern.compile("[A-Za-z0-9._-]{1,200}");

    private final ProviderAccountProperties properties;
    private final ObjectMapper json;

    public ProviderSecrets(ProviderAccountProperties properties, ObjectMapper json) {
        this.properties = properties;
        this.json = json;
    }

    public boolean configured() {
        return properties.hasSecretsDir();
    }

    /** Stable file name of one account: readable key parts plus a short hash, so two keys never share a file. */
    public static String secretRef(Key key) {
        String readable = (key.platformCode() + "__" + key.providerId() + "__" + key.gateway() + "__"
                + key.purpose().name()).replaceAll("[^A-Za-z0-9._-]", "_");
        if (readable.length() > 150) {
            readable = readable.substring(0, 150);
        }
        String hash = RequestHash.of("provider-account", "platform", key.platformCode(), "provider",
                key.providerId(), "gateway", key.gateway(), "purpose", key.purpose().name()).substring(0, 12);
        return readable + "__" + hash + ".json";
    }

    /** Writes (or replaces) the credentials of one account atomically with mode 600 and returns the file name. */
    public String write(Key key, String clientId, String clientSecret) {
        Path dir = directory();
        String name = secretRef(key);
        try {
            Files.createDirectories(dir);
            Path temp = dir.resolve("." + name + ".tmp");
            Files.deleteIfExists(temp);
            try {
                Files.createFile(temp, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
            } catch (FileAlreadyExistsException raced) {
                throw new IllegalStateException("Another import is writing " + name, raced);
            }
            String body = json.createObjectNode().put("clientId", clientId).put("clientSecret", clientSecret)
                    .toString();
            Files.writeString(temp, body, StandardCharsets.UTF_8);
            try {
                Files.move(temp, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException notAtomic) {
                Files.move(temp, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
            }
            Files.setPosixFilePermissions(dir.resolve(name), PosixFilePermissions.fromString("rw-------"));
            return name;
        } catch (IOException failure) {
            throw new UncheckedIOException("Cannot write the secret file of " + key, failure);
        }
    }

    /** The credentials behind {@code secretRef}, or empty when the file is missing or unreadable. */
    public Optional<SourceCredentials> read(String secretRef) {
        if (!configured() || secretRef == null || !SAFE_NAME.matcher(secretRef).matches()) {
            return Optional.empty();
        }
        Path file = directory().resolve(secretRef);
        try {
            JsonNode node = json.readTree(Files.readString(file, StandardCharsets.UTF_8));
            String clientId = node.path("clientId").asText("");
            String clientSecret = node.path("clientSecret").asText("");
            if (clientId.isBlank() || clientSecret.isBlank()) {
                return Optional.empty();
            }
            return Optional.of(new SourceCredentials(clientId, clientSecret));
        } catch (IOException unreadable) {
            return Optional.empty();
        }
    }

    private Path directory() {
        if (!configured()) {
            throw new IllegalStateException("cp.payment.provider-accounts.secrets-dir (PROVIDER_ACCOUNT_SECRETS_DIR) "
                    + "is not set");
        }
        return properties.secretsPath().toAbsolutePath().normalize();
    }
}
