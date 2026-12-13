package vn.rmit.roomscanner.cp.identity.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;


public final class ActivationTokens {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final int UUID_LENGTH = 36;

    private ActivationTokens() {
    }

    public static Issued issue(UUID userId) {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String value = userId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new Issued(UUID.randomUUID(), value, hash(value));
    }

    //The owner of a token, or empty when the token is malformed
    public static Optional<UUID> userIdOf(String token) {
        if (token == null || token.length() <= UUID_LENGTH + 1 || token.charAt(UUID_LENGTH) != '.') {
            return Optional.empty();
        }
        try {
            return Optional.of(UUID.fromString(token.substring(0, UUID_LENGTH)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public static byte[] hash(String token) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }

    //A new token: its row id, the value for the email link, and the hash to store
    public record Issued(UUID tokenId, String value, byte[] hash) {}
}
