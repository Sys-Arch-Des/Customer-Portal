package vn.rmit.roomscanner.cp.identity.service;

import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

public final class RefreshTokens {
    private static final SecureRandom RANDOM = new SecureRandom();

    private RefreshTokens() {
    }

    public static Issued issue(short shardId, UUID sessionId) {
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String value = shardId + "." + sessionId + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        return new Issued(value, ActivationTokens.hash(value));
    }

    //Empty when the value cannot be a refresh token we issued
    public static Optional<Parsed> parse(String token) {
        if (token == null || token.length() > 128) {
            return Optional.empty();
        }
        String[] parts = token.split("\\.", -1);
        if (parts.length != 3 || parts[0].isEmpty() || parts[0].length() > 4 || parts[2].isEmpty()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Parsed(Short.parseShort(parts[0]), UUID.fromString(parts[1]),
                    ActivationTokens.hash(token)));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    //Constant-time comparison
    public static boolean matches(byte[] storedHash, byte[] presentedHash) {
        return MessageDigest.isEqual(storedHash, presentedHash);
    }

    public record Issued(String value, byte[] hash) {
    }

    public record Parsed(short shardId, UUID sessionId, byte[] hash) {
    }
}
