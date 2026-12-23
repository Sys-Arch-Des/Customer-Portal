package vn.rmit.roomscanner.cp.notification.realtime;

import java.text.ParseException;
import java.time.Instant;
import java.util.Base64;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.spec.SecretKeySpec;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

/* Checks the access token of a STOMP CONNECT frame with the Gateway's rules. A browser cannot set headers on the
 * WebSocket handshake, so {@code /ws} is public at the Gateway and the token arrives here.
 */
@Component
public class AccessTokens {
    private static final Logger log = LoggerFactory.getLogger(AccessTokens.class);

    public record Access(UUID userId, String role, String sessionId, Instant expiresAt) {
    }

    private final DirectDecrypter decrypter; // null when JWE_KEY_BASE64 is not set
    private final StringRedisTemplate redis;

    public AccessTokens(@Value("${cp.notification.jwe-key-base64:}") String keyBase64, StringRedisTemplate redis) {
        this.redis = redis;
        if (keyBase64.isBlank()) {
            log.warn("JWE_KEY_BASE64 is not set: every live notification connection is refused");
            this.decrypter = null;
            return;
        }
        byte[] key = Base64.getDecoder().decode(keyBase64.trim());
        if (key.length != 32) {
            throw new IllegalStateException("JWE_KEY_BASE64 must decode to 32 bytes for A256GCM");
        }
        try {
            this.decrypter = new DirectDecrypter(new SecretKeySpec(key, "AES"));
        } catch (JOSEException e) {
            throw new IllegalStateException("JWE_KEY_BASE64 was rejected", e);
        }
    }

    // Empty when the token is malformed, not made with our key, or expired.
    public Optional<Access> read(String token) {
        if (decrypter == null || token == null) {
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
            String role = claims.getStringClaim("role");
            String sessionId = claims.getStringClaim("sid");
            if (claims.getExpirationTime() == null || claims.getSubject() == null || role == null || sessionId == null
                    || !claims.getExpirationTime().toInstant().isAfter(Instant.now())) {
                return Optional.empty();
            }
            return Optional.of(new Access(UUID.fromString(claims.getSubject()), role,
                    UUID.fromString(sessionId).toString(), claims.getExpirationTime().toInstant()));
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    // True after logout (CP-LOGIN-M04). Throws when the revocation Redis cannot be reached.
    public boolean isRevoked(Access access) {
        return Boolean.TRUE.equals(redis.hasKey("revoked:sid:" + access.sessionId()));
    }
}
