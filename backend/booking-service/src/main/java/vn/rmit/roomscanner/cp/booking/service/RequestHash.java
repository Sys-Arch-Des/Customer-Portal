package vn.rmit.roomscanner.cp.booking.service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;

/**
 * SHA-256 of the operation scope and canonical payload (ERD {@code request_hash}). Fields are written in a fixed
 * order with their names, so JSON key order, whitespace and omitted defaults cannot change the hash.
 */
final class RequestHash {
    private RequestHash() {
    }

    static String of(String operation, Object... namesAndValues) {
        if (namesAndValues.length % 2 != 0) {
            throw new IllegalArgumentException("Expected name/value pairs");
        }
        StringBuilder canonical = new StringBuilder(operation);
        for (int i = 0; i < namesAndValues.length; i += 2) {
            canonical.append('\n').append(namesAndValues[i]).append('=')
                    .append(Objects.toString(namesAndValues[i + 1], ""));
        }
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(canonical.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }
}
