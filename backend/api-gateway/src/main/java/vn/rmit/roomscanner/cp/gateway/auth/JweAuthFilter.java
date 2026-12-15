package vn.rmit.roomscanner.cp.gateway.auth;

import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;
import vn.rmit.roomscanner.cp.gateway.auth.AccessTokenReader.AccessClaims;
import vn.rmit.roomscanner.cp.gateway.filter.StripIdentityHeadersFilter;
import vn.rmit.roomscanner.cp.gateway.web.ApiErrors;

@Component
public class JweAuthFilter implements GlobalFilter, Ordered {
    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 20;

    private static final Logger log = LoggerFactory.getLogger(JweAuthFilter.class);

    private enum Session { ACTIVE, REVOKED, UNKNOWN }

    private final AccessTokenReader tokens;
    private final RevocationCheck revocation;

    public JweAuthFilter(AccessTokenReader tokens, RevocationCheck revocation) {
        this.tokens = tokens;
        this.revocation = revocation;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        boolean isPublic = PublicRoutes.isPublic(exchange.getRequest());
        String token = bearerToken(exchange.getRequest().getHeaders().getFirst(HttpHeaders.AUTHORIZATION));
        if (token == null) {
            return isPublic ? chain.filter(exchange)
                    : unauthorized(exchange, "AUTHENTICATION_REQUIRED", "Sign in to continue.");
        }
        Optional<AccessClaims> read = tokens.read(token);
        if (read.isEmpty()) {
            return isPublic ? chain.filter(exchange) : unauthorized(exchange, "UNAUTHENTICATED", "Sign in again.");
        }
        AccessClaims claims = read.get();
        return revocation.isRevoked(claims.sessionId())
                .map(revoked -> revoked ? Session.REVOKED : Session.ACTIVE)
                .defaultIfEmpty(Session.UNKNOWN)
                .onErrorResume(e -> {
                    log.warn("Revocation Redis unavailable: {}", e.getClass().getSimpleName());
                    return Mono.just(Session.UNKNOWN);
                })
                .flatMap(session -> switch (session) {
                    case ACTIVE -> chain.filter(withIdentity(exchange, claims));
                    case REVOKED -> isPublic ? chain.filter(exchange)
                            : unauthorized(exchange, "UNAUTHENTICATED", "Sign in again.");
                    // Fail closed: without Redis we cannot tell a logged-out token from a live one
                    case UNKNOWN -> isPublic ? chain.filter(exchange)
                            : ApiErrors.serviceUnavailable(exchange.getResponse());
                });
    }

    static String bearerToken(String authorizationHeader) {
        if (authorizationHeader == null || !authorizationHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            return null;
        }
        String token = authorizationHeader.substring(7).trim();
        return token.isEmpty() ? null : token;
    }

    private static ServerWebExchange withIdentity(ServerWebExchange exchange, AccessClaims claims) {
        return exchange.mutate()
                .request(r -> r.headers(h -> {
                    h.set(StripIdentityHeadersFilter.USER_ID, claims.userId());
                    h.set(StripIdentityHeadersFilter.USER_ROLE, claims.role());
                }))
                .build();
    }

    private static Mono<Void> unauthorized(ServerWebExchange exchange, String code, String message) {
        exchange.getResponse().getHeaders().set(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
        return ApiErrors.write(exchange.getResponse(), HttpStatus.UNAUTHORIZED, code, message, false);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
