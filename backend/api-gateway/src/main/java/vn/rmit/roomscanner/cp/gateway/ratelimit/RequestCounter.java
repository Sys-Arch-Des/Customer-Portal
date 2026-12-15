package vn.rmit.roomscanner.cp.gateway.ratelimit;

import java.time.Duration;

import reactor.core.publisher.Mono;

public interface RequestCounter {
    Mono<Long> increment(String key, Duration ttl);
}