package vn.rmit.roomscanner.cp.gateway.auth;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

class JweAuthFilterTests {
    private final AccessTokenReader reader = new AccessTokenReader(TestTokens.KEY, Clock.systemUTC());
    private final AtomicReference<ServerWebExchange> forwarded = new AtomicReference<>();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.set(exchange);
        return Mono.empty();
    };

    private JweAuthFilter filter(Set<String> revokedSessions) {
        return new JweAuthFilter(reader, sid -> Mono.just(revokedSessions.contains(sid)));
    }

    private static MockServerWebExchange get(String path, String token) {
        MockServerHttpRequest.BaseBuilder<?> request = MockServerHttpRequest.get(path);
        if (token != null) {
            request.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return MockServerWebExchange.from(request);
    }

    private static String forwardedHeader(ServerWebExchange exchange, String name) {
        return exchange.getRequest().getHeaders().getFirst(name);
    }

    @Test
    void protectedRouteWithoutATokenGets401() {
        MockServerWebExchange exchange = get("/api/v1/customers/me", null);
        filter(Set.of()).filter(exchange, chain).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("AUTHENTICATION_REQUIRED");
    }

    @Test
    void validTokenForwardsTheVerifiedUserIdAndRole() {
        filter(Set.of()).filter(get("/api/v1/customers/me", TestTokens.valid()), chain).block();

        assertThat(forwardedHeader(forwarded.get(), "X-User-Id")).isEqualTo(TestTokens.USER_ID);
        assertThat(forwardedHeader(forwarded.get(), "X-User-Role")).isEqualTo("CUSTOMER");
    }

    @Test
    void expiredTokenGets401() {
        String expired = TestTokens.token(TestTokens.KEY, TestTokens.SESSION_ID, Instant.now().minusSeconds(1));
        MockServerWebExchange exchange = get("/api/v1/customers/me", expired);
        filter(Set.of()).filter(exchange, chain).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("UNAUTHENTICATED");
    }

    @Test
    void revokedSessionGets401() {
        MockServerWebExchange exchange = get("/api/v1/customers/me", TestTokens.valid());
        filter(Set.of(TestTokens.SESSION_ID)).filter(exchange, chain).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void revocationRedisDownOnAProtectedRouteGets503() {
        JweAuthFilter filter = new JweAuthFilter(reader, sid -> Mono.error(new IllegalStateException("redis down")));
        MockServerWebExchange exchange = get("/api/v1/customers/me", TestTokens.valid());
        filter.filter(exchange, chain).block();

        assertThat(forwarded.get()).isNull();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    }

    @Test
    void publicRouteWorksWithoutAToken() {
        filter(Set.of()).filter(get("/api/v1/providers", null), chain).block();

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwardedHeader(forwarded.get(), "X-User-Id")).isNull();
    }

    @Test
    void publicRouteTreatsABadTokenAsAGuest() {
        filter(Set.of()).filter(get("/api/v1/providers", "not-a-token"), chain).block();

        assertThat(forwarded.get()).isNotNull();
        assertThat(forwardedHeader(forwarded.get(), "X-User-Id")).isNull();
    }

    @Test
    void theDisplayExchangeRateIsPublicButPaymentsAreNot() {
        filter(Set.of()).filter(get("/api/v1/payments/exchange-rates", null), chain).block();
        assertThat(forwarded.get()).isNotNull();

        MockServerWebExchange payment = get("/api/v1/payments/" + java.util.UUID.randomUUID(), null);
        forwarded.set(null);
        filter(Set.of()).filter(payment, chain).block();
        assertThat(forwarded.get()).isNull();
        assertThat(payment.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }

    @Test
    void writingAReviewIsNotPublicEvenThoughReadingIs() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/v1/providers/p-1/reviews"));
        filter(Set.of()).filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    }
}
