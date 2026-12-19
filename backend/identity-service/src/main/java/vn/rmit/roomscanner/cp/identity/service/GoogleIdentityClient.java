package vn.rmit.roomscanner.cp.identity.service;

import java.net.MalformedURLException;
import java.net.URI;
import java.net.URL;
import java.text.ParseException;
import java.time.Duration;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.proc.ConfigurableJWTProcessor;
import com.nimbusds.jwt.proc.DefaultJWTClaimsVerifier;
import com.nimbusds.jwt.proc.DefaultJWTProcessor;

import vn.rmit.roomscanner.cp.identity.config.GoogleSettings;
import vn.rmit.roomscanner.cp.identity.domain.GoogleIdentity;
import vn.rmit.roomscanner.cp.identity.error.ApiException;

@Component
public class GoogleIdentityClient implements GoogleIdentityVerifier{
    private static final Logger log = LoggerFactory.getLogger(GoogleIdentityClient.class);
    static final String TOKEN_URL = "https://oauth2.googleapis.com/token";
    static final String JWKS_URL = "https://www.googleapis.com/oauth2/v3/certs";
    private static final Set<String> ISSUERS = Set.of("https://accounts.google.com", "accounts.google.com");

    private final GoogleSettings settings;
    private final RestClient http;
    private final ConfigurableJWTProcessor<SecurityContext> processor;

    @Autowired
    public GoogleIdentityClient(GoogleSettings settings, RestClient.Builder builder) {
        this(settings, builder, JWKSourceBuilder.create(url(JWKS_URL)).build());
    }

    GoogleIdentityClient(GoogleSettings settings, RestClient.Builder builder, JWKSource<SecurityContext> keys) {
        this.settings = settings;
        SimpleClientHttpRequestFactory timeouts = new SimpleClientHttpRequestFactory();
        timeouts.setConnectTimeout(Duration.ofSeconds(3));
        timeouts.setReadTimeout(Duration.ofSeconds(5));
        this.http = builder.requestFactory(timeouts).build();

        // Signature (RS256 with Google's published keys), audience = our client ID, and expiry.
        DefaultJWTProcessor<SecurityContext> jwt = new DefaultJWTProcessor<>();
        jwt.setJWSKeySelector(new JWSVerificationKeySelector<>(JWSAlgorithm.RS256, keys));
        jwt.setJWTClaimsSetVerifier(new DefaultJWTClaimsVerifier<>(
                settings.clientId(), null, Set.of("iss", "sub", "email", "exp")));
        this.processor = jwt;
    }

    @Override
    public GoogleIdentity exchange(String authorizationCode, String redirectUri) {
        if (!settings.configured()) {
            throw ApiException.unavailable("Google sign-in is not available right now.");
        }
        // Only our own callback page may receive codes for this client.
        if (!settings.redirectUri().equals(redirectUri)) {
            throw ApiException.fieldError(HttpStatus.BAD_REQUEST, "VALIDATION_ERROR", "redirectUri",
                    "This redirect URI is not allowed.");
        }
        return verify(requestIdToken(authorizationCode));
    }

    private String requestIdToken(String authorizationCode) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "authorization_code");
        form.add("code", authorizationCode);
        form.add("client_id", settings.clientId());
        form.add("client_secret", settings.clientSecret());
        form.add("redirect_uri", settings.redirectUri());
        try {
            TokenResponse body = http.post()
                    .uri(TOKEN_URL)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TokenResponse.class);
            if (body == null || body.idToken() == null) {
                throw signInFailed();
            }
            return body.idToken();
        } catch (HttpClientErrorException rejected) {
            // 400 invalid_grant: the code expired, was already used, or was not issued to us.
            throw signInFailed();
        } catch (RestClientException unreachable) {
            log.warn("Google token endpoint unavailable: {}", unreachable.getClass().getSimpleName());
            throw ApiException.unavailable("Google sign-in is not available right now. Try again.");
        }
    }

    GoogleIdentity verify(String idToken) {
        JWTClaimsSet claims;
        try {
            claims = processor.process(idToken, null);
        } catch (ParseException | BadJOSEException invalid) {
            throw signInFailed();
        } catch (JOSEException keysUnavailable) {
            log.warn("Google signing keys unavailable: {}", keysUnavailable.getClass().getSimpleName());
            throw ApiException.unavailable("Google sign-in is not available right now. Try again.");
        }
        if (!ISSUERS.contains(claims.getIssuer())) {
            throw signInFailed();
        }
        try {
            if (!Boolean.TRUE.equals(claims.getBooleanClaim("email_verified"))) {
                throw ApiException.of(HttpStatus.FORBIDDEN, "GOOGLE_EMAIL_NOT_VERIFIED",
                        "Verify your Google email address, then try again.");
            }
            return new GoogleIdentity(claims.getSubject(), claims.getStringClaim("email"),
                    claims.getStringClaim("name"));
        } catch (ParseException malformed) {
            throw signInFailed();
        }
    }

    private static ApiException signInFailed() {
        return ApiException.of(HttpStatus.UNAUTHORIZED, "GOOGLE_SIGN_IN_FAILED", "Google sign-in failed. Try again.");
    }

    private static URL url(String value) {
        try {
            return URI.create(value).toURL();
        } catch (MalformedURLException e) {
            throw new IllegalStateException(e);
        }
    }

    // Google also returns access_token, expires_in, scope and token_type; only the ID token is used.
    @JsonIgnoreProperties(ignoreUnknown = true)
    record TokenResponse(@JsonProperty("id_token") String idToken) {
    }
}
