package vn.rmit.roomscanner.cp.identity.service;

import java.text.ParseException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Date;
import java.util.Optional;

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

import vn.rmit.roomscanner.cp.identity.config.GoogleSettings;
import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.domain.GoogleIdentity;

@Component
public class GoogleRegistrationTokens {
    private static final String PURPOSE = "google-registration";
    private static final JWEHeader HEADER = new JWEHeader.Builder(JWEAlgorithm.DIR, EncryptionMethod.A256GCM)
            .type(JOSEObjectType.JWT)
            .build();

    private final DirectEncrypter encrypter;
    private final DirectDecrypter decrypter;
    private final Duration ttl;
    private final Clock clock;

    @Autowired
    public GoogleRegistrationTokens(SessionSettings session, GoogleSettings google) {
        this(session.session().jweKeyBase64(), google.registrationTtl(), Clock.systemUTC());
    }

    GoogleRegistrationTokens(String keyBase64, Duration ttl, Clock clock) {
        try {
            this.encrypter = new DirectEncrypter(AccessTokens.key(keyBase64));
            this.decrypter = new DirectDecrypter(AccessTokens.key(keyBase64));
        } catch (JOSEException e) {
            throw new IllegalStateException("JWE_KEY_BASE64 was rejected", e);
        }
        this.ttl = ttl;
        this.clock = clock;
    }

    public Issued issue(GoogleIdentity identity) {
        Instant now = clock.instant().truncatedTo(ChronoUnit.SECONDS);
        Instant expiresAt = now.plus(ttl);
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(identity.subject())
                .claim("purpose", PURPOSE)
                .claim("email", identity.email())
                .claim("name", identity.name())
                .issueTime(Date.from(now))
                .expirationTime(Date.from(expiresAt))
                .build();
        EncryptedJWT jwt = new EncryptedJWT(HEADER, claims);
        try {
            jwt.encrypt(encrypter);
        } catch (JOSEException e) {
            throw new IllegalStateException("Could not encrypt the registration token", e);
        }
        return new Issued(jwt.serialize(), expiresAt);
    }

    //Empty when the token is malformed, not ours, not a registration token, or expired
    public Optional<GoogleIdentity> read(String token) {
        try {
            EncryptedJWT jwt = EncryptedJWT.parse(token);
            if (!JWEAlgorithm.DIR.equals(jwt.getHeader().getAlgorithm())
                    || !EncryptionMethod.A256GCM.equals(jwt.getHeader().getEncryptionMethod())) {
                return Optional.empty();
            }
            jwt.decrypt(decrypter);
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            Date exp = claims.getExpirationTime();
            if (!PURPOSE.equals(claims.getStringClaim("purpose")) || claims.getSubject() == null
                    || claims.getStringClaim("email") == null
                    || exp == null || !exp.toInstant().isAfter(clock.instant())) {
                return Optional.empty();
            }
            return Optional.of(new GoogleIdentity(claims.getSubject(), claims.getStringClaim("email"),
                    claims.getStringClaim("name")));
        } catch (ParseException | JOSEException | IllegalStateException e) {
            return Optional.empty();
        }
    }

    public record Issued(String token, Instant expiresAt) {
    }
}
