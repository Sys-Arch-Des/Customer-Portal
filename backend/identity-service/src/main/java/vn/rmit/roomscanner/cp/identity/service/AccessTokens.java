package vn.rmit.roomscanner.cp.identity.service;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.Date;
import java.util.Optional;
import java.util.UUID;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.nimbusds.jose.EncryptionMethod;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JOSEObjectType;
import com.nimbusds.jose.JWEAlgorithm;
import com.nimbusds.jose.JWEHeader;
import com.nimbusds.jose.crypto.DirectDecrypter;
import com.nimbusds.jose.crypto.DirectEncrypter;
import com.nimbusds.jwt.EncryptedJWT;
import com.nimbusds.jwt.JWTClaimsSet;

import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.service.ActivationTokens.Issued;

@Component
public class AccessTokens {
    private static final JWEHeader HEADER = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
            .type(JOSEObjectType.JWT)
            .build();

    private final DirectEncrypter encrypter;
    private final DirectDecrypter decrypter;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public AccessTokens(SessionSettings settings) {
        this(settings.session().jweKeyBase64(), settings.session().accessTtl(), Clock.systemUTC());
    }

    AccessTokens(String keyBase64, Duration ttl, Clock clock) {
        SecretKey key = key(keyBase64);
        try {
            this.encrypter = new DirectEncrypter(key);
            this.decrypter = new DirectDecrypter(key);
        } catch (JOSEException e) {
            throw new IllegalStateException("JWE_KEY_BASE64 was rejected", e);
        }
        this.ttl = ttl;
        this.clock = clock;
    }

    static SecretKey key(String keyBase64) {
        if (keyBase64 == null || keyBase64.isBlank()) {
            throw new IllegalStateException("JWE_KEY_BASE64 is not set");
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

    public Issued issue(UUID userId, String role, UUID sessionId) {
        return issue(userId, role, sessionId, null);
    }

    //googleSubject is null for a local account. For a Google SSO account the token also carries the Google
    //identity (HTTP-04, M2-21 AC3): idp = GOOGLE and google_sub = Google's stable account ID.
    public Issued issue(UUID userId, String role, UUID sessionId, String googleSubject) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS); //JWT times are whole seconds
        Instant expiresAt = now.plus(ttl);
        JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                .subject(userId.toString())
                .claim("role", role)
                .claim("sid", sessionId.toString())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt));
        if (googleSubject != null) {
            builder.claim("idp", "GOOGLE").claim("google_sub", googleSubject);
        }
        JWTClaimsSet claims = builder.build();
        EncryptedJWT jwt = new EncryptedJWT(HEADER, claims);
        try {
            jwt.encrypt(encrypter);
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not encrypt the access token", e);
        }
        return new Issued(jwt.serialize(), expiresAt);
    }

    //Empty when the token is malformed, not made with our key, or expired. Revocation is checked by the caller.
    public Optional<Claims> read(String token) {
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
            return Optional.of(new Claims(UUID.fromString(subject), role, UUID.fromString(sid), exp.toInstant()));
        } catch (ParseException | JOSEException | IllegalArgumentException e) {
            return Optional.empty();
        }
    }

    //Time left before the token expires: the TTL of its revoked:sid entry
    public Duration remaining(Claims claims) {
        return Duration.between(clock.instant(), claims.expiresAt());
    }

    public record Issued(String token, Instant expiresAt) {
    }

    public record Claims(UUID userId, String role, UUID sessionId, Instant expiresAt) {
    }
}
