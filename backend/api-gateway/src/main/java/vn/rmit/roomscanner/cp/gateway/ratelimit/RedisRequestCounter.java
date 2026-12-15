package vn.rmit.roomscanner.cp.gateway.ratelimit;

import java.time.Duration;

import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public class RedisRequestCounter implements RequestCounter {
    private final ReactiveStringRedisTemplate redis;

    public RedisRequestCounter(ReactiveStringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Mono<Long> increment(String key, Duration ttl) {
        return redis.opsForValue().increment(key)
                .flatMap(count -> count == 1
                        ? redis.expire(key, ttl).thenReturn(count)
                        : Mono.just(count));
    }
}
