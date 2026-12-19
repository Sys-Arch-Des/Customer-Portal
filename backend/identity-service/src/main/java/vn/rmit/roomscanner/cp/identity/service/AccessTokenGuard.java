package vn.rmit.roomscanner.cp.identity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.RevocationRepository;

@Component
public class AccessTokenGuard {
    private static final Logger log = LoggerFactory.getLogger(AccessTokenGuard.class);

    private final AccessTokens accessTokens;
    private final RevocationRepository revocation;

    public AccessTokenGuard(AccessTokens accessTokens, RevocationRepository revocation) {
        this.accessTokens = accessTokens;
        this.revocation = revocation;
    }

    public AccessTokens.Claims authenticate(String authorizationHeader) {
        AccessTokens.Claims claims = accessTokens.read(bearerToken(authorizationHeader))
                .orElseThrow(AccessTokenGuard::unauthenticated);
        boolean revoked;
        try {
            revoked = revocation.isRevoked(claims.sessionId());
        } catch (RuntimeException e) {
            log.warn("Revocation Redis unavailable: {}", e.getClass().getSimpleName());
            throw ApiException.unavailable("The service is temporarily unavailable. Try again.");
        }
        if (revoked) {
            throw unauthenticated();
        }
        return claims;
    }

    //The token after "Bearer ", or null
    public static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        return authorizationHeader.substring(7).trim();
    }

    public static ApiException unauthenticated() {
        return ApiException.of(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Sign in again.");
    }
}

