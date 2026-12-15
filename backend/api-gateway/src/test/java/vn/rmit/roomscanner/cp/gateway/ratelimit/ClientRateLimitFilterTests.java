package vn.rmit.roomscanner.cp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetSocketAddress;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

class ClientRateLimitFilterTests {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-15T10:00:15Z"), ZoneOffset.UTC);

    private final Map<String, Long> counts = new ConcurrentHashMap<>();
    private final RequestCounter memoryCounter = (key, ttl) -> Mono.just(counts.merge(key, 1L, Long::sum));
    private final AtomicInteger forwarded = new AtomicInteger();
    private final GatewayFilterChain chain = exchange -> {
        forwarded.incrementAndGet();
        return Mono.empty();
    };

    private ClientRateLimitFilter filter(RequestCounter counter) {
        return new ClientRateLimitFilter(counter, new ClientIpResolver(1), 100, 20, Duration.ofSeconds(60), CLOCK);
    }

    private static MockServerWebExchange get(String path, String ip) {
        return MockServerWebExchange.from(MockServerHttpRequest.get(path)
                .remoteAddress(new InetSocketAddress(ip, 50000)).build());
    }

    private static MockServerWebExchange login(String ip) {
        return MockServerWebExchange.from(MockServerHttpRequest.post("/api/v1/auth/login")
                .remoteAddress(new InetSocketAddress(ip, 50000)).build());
    }

    @Test
    void the101stRequestInAWindowGets429WithRetryAfter() {
        ClientRateLimitFilter filter = filter(memoryCounter);
        for (int i = 0; i < 100; i++) {
            filter.filter(get("/api/v1/providers", "203.0.113.7"), chain).block();
        }
        MockServerWebExchange blocked = get("/api/v1/providers", "203.0.113.7");
        filter.filter(blocked, chain).block();

        assertThat(forwarded).hasValue(100);
        assertThat(blocked.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(blocked.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("45");
        assertThat(blocked.getResponse().getBodyAsString().block()).contains("\"code\":\"RATE_LIMITED\"");
    }

    @Test
    void the21stLoginGets429ButOtherRoutesStillWork() {
        ClientRateLimitFilter filter = filter(memoryCounter);
        for (int i = 0; i < 20; i++) {
            filter.filter(login("203.0.113.8"), chain).block();
        }
        MockServerWebExchange blockedLogin = login("203.0.113.8");
        filter.filter(blockedLogin, chain).block();
        MockServerWebExchange search = get("/api/v1/providers", "203.0.113.8");
        filter.filter(search, chain).block();

        assertThat(blockedLogin.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(search.getResponse().getStatusCode()).isNull(); // not blocked, passed to the chain
        assertThat(forwarded).hasValue(21);
    }

    @Test
    void eachClientIpHasItsOwnLimit() {
        ClientRateLimitFilter filter = filter(memoryCounter);
        for (int i = 0; i < 20; i++) {
            filter.filter(login("203.0.113.9"), chain).block();
        }
        MockServerWebExchange otherClient = login("198.51.100.1");
        filter.filter(otherClient, chain).block();

        assertThat(otherClient.getResponse().getStatusCode()).isNull();
    }

    @Test
    void usesTheLastForwardedForEntryNotTheProxyAddress() {
        ClientRateLimitFilter filter = filter(memoryCounter);
        MockServerWebExchange viaNginx = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/providers")
                .remoteAddress(new InetSocketAddress("172.18.0.5", 40000))
                .header("X-Forwarded-For", "1.2.3.4, 203.0.113.10")
                .build());
        filter.filter(viaNginx, chain).block();

        assertThat(counts).containsKey("cp:ratelimit:all:203.0.113.10:" + (CLOCK.instant().getEpochSecond() / 60));
    }

    @Test
    void redisDownLetsTheRequestThrough() {
        ClientRateLimitFilter filter = filter((key, ttl) -> Mono.error(new IllegalStateException("redis down")));
        MockServerWebExchange exchange = get("/api/v1/providers", "203.0.113.11");
        filter.filter(exchange, chain).block();

        assertThat(forwarded).hasValue(1);
    }
}
