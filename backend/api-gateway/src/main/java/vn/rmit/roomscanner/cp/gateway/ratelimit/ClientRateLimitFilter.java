package vn.rmit.roomscanner.cp.gateway.ratelimit;

import java.time.Clock;
import java.time.Duration;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;
import vn.rmit.roomscanner.cp.gateway.web.ApiErrors;

@Component
public class ClientRateLimitFilter implements GlobalFilter, Ordered {

    public static final int ORDER = Ordered.HIGHEST_PRECEDENCE + 10;

    private static final Logger log = LoggerFactory.getLogger(ClientRateLimitFilter.class);
    private static final List<PathPattern> LOGIN_PATHS = List.of(
            PathPatternParser.defaultInstance.parse("/api/v1/auth/login"),
            PathPatternParser.defaultInstance.parse("/api/v1/auth/google/**"));

    private final RequestCounter counter;
    private final ClientIpResolver clientIp;
    private final int requestLimit;
    private final int loginLimit;
    private final Duration window;
    private final Clock clock;

    @Autowired
    public ClientRateLimitFilter(RequestCounter counter, ClientIpResolver clientIp,
            @Value("${cp.gateway.rate-limit.requests:100}") int requestLimit,
            @Value("${cp.gateway.rate-limit.login-requests:20}") int loginLimit,
            @Value("${cp.gateway.rate-limit.window:60s}") Duration window) {
        this(counter, clientIp, requestLimit, loginLimit, window, Clock.systemUTC());
    }

    ClientRateLimitFilter(RequestCounter counter, ClientIpResolver clientIp, int requestLimit, int loginLimit,
            Duration window, Clock clock) {
        this.counter = counter;
        this.clientIp = clientIp;
        this.requestLimit = requestLimit;
        this.loginLimit = loginLimit;
        this.window = window;
        this.clock = clock;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        String ip = clientIp.resolve(exchange);
        long windowSeconds = window.toSeconds();
        long now = clock.instant().getEpochSecond();
        long windowIndex = now / windowSeconds;
        long retryAfter = windowSeconds - (now % windowSeconds);

        Mono<Boolean> allowed = withinLimit("all", ip, windowIndex, requestLimit);
        if (isLogin(exchange)) {
            allowed = allowed.flatMap(ok -> ok
                    ? withinLimit("login", ip, windowIndex, loginLimit)
                    : Mono.just(false));
        }
        return allowed
                .onErrorResume(e -> {
                    log.warn("Rate-limit Redis unavailable, request allowed: {}", e.getClass().getSimpleName());
                    return Mono.just(true);
                })
                .flatMap(ok -> ok ? chain.filter(exchange) : tooManyRequests(exchange, retryAfter));
    }

    private Mono<Boolean> withinLimit(String bucket, String ip, long windowIndex, int limit) {
        String key = "cp:ratelimit:" + bucket + ":" + ip + ":" + windowIndex;
        return counter.increment(key, window.multipliedBy(2)).map(count -> count <= limit);
    }

    private static boolean isLogin(ServerWebExchange exchange) {
        var path = exchange.getRequest().getPath().pathWithinApplication();
        return LOGIN_PATHS.stream().anyMatch(p -> p.matches(path));
    }

    private static Mono<Void> tooManyRequests(ServerWebExchange exchange, long retryAfter) {
        exchange.getResponse().getHeaders().set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
        return ApiErrors.write(exchange.getResponse(), HttpStatus.TOO_MANY_REQUESTS, "RATE_LIMITED",
                "Too many requests. Try again later.", true);
    }

    @Override
    public int getOrder() {
        return ORDER;
    }
}
