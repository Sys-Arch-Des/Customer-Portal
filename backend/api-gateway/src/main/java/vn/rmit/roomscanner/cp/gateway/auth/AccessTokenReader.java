package vn.rmit.roomscanner.cp.gateway.auth;

import java.text.ParseException;
import java.time.Clock;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

@Component
public class AccessTokenReader {
    private final DirectDecrypter decrypter;
    private final Clock clock;

    @Autowired
    public AccessTokenReader(@Value("${cp.gateway.jwe-key-base64:}") String keyBase64) {
        this(keyBase64, Clock.systemUTC());
    }

    AccessTokenReader(String keyBase64, Clock clock) {
        try {
            this.decrypter = new DirectDecrypter(key(keyBase64));
        } catch (JOSEException e) {
            throw new IllegalStateException("JWE_KEY_BASE64 was rejected", e);
        }
        this.clock = clock;
    }

    static SecretKey key(String keyBase64) {
        if (keyBase64 == null || keyBase64.isBlank()) {
            throw new IllegalStateException("JWE_KEY_BASE64 is not set (same value as identity-service)");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(keyBase64.trim());
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("JWE_KEY_BASE64 is not valid base64", e);
        }
        if (bytes.length != 32) {
            throw new IllegalStateException("JWE_KEY_BASE64 must decode to 32 bytes for A256GCM");
        }
        return new SecretKeySpec(bytes, "AES");
    }

    /** Empty when the token is malformed, not made with our key, or expired. Revocation is checked by the caller. */
    public Optional<AccessClaims> read(String token) {
        if (token == null || token.isBlank()) {
            return Optional.empty();
        }
        try {
            EncryptedJWT jwt = EncryptedJWT.parse(token);
            if (!JWEAlgorithm.DIR.equals(jwt.getHeader().getAlgorithm())
                    || !EncryptionMethod.A256GCM.equals(jwt.getHeader().getEncryptionMethod())) {
                return Optional.empty();
            }
            jwt.decrypt(decrypter);
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date exp = claims.getExpirationTime();
            String subject = claims.getSubject();
            String role = claims.getStringClaim("role");
            String sid = claims.getStringClaim("sid");
            if (exp == null || subject == null || role == null || sid == null
                    || !exp.toInstant().isAfter(clock.instant())) {
                return Optional.empty();
            }
            // Parsing checks the IDs are real UUIDs before they go into headers
            return Optional.of(new AccessClaims(UUID.fromString(subject).toString(), role,
                    UUID.fromString(sid).toString()));
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    public record AccessClaims(String userId, String role, String sessionId) {
    }
}
