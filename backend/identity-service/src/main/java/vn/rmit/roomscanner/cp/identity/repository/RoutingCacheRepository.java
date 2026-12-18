package vn.rmit.roomscanner.cp.identity.repository;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RoutingCacheRepository {
    private static final Logger log = LoggerFactory.getLogger(RoutingCacheRepository.class);
    private static final Duration TTL = Duration.ofDays(7);

    private final StringRedisTemplate redis;

    public RoutingCacheRepository(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public static String emailKey(String emailNormalized) {
        return "identity:route:email:" + emailNormalized;
    }

    public void putEmailRoute(String emailNormalized, short shardId) {
        try {
            redis.opsForValue().set(emailKey(emailNormalized), Short.toString(shardId), TTL);
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, route not cached: {}", e.getClass().getSimpleName());
        }
    }

    public Optional<Short> findEmailRoute(String emailNormalized) {
        try {
            String value = redis.opsForValue().get(emailKey(emailNormalized));
            return value == null ? Optional.empty() : Optional.of(Short.valueOf(value));
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, using the directory: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    //Before a shard move: login must not follow the old shard from the cache
    public void evictEmailRoute(String emailNormalized) {
        try {
            redis.delete(emailKey(emailNormalized));
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, route not evicted: {}", e.getClass().getSimpleName());
        }
    }

    public static String sessionKey(UUID sessionId) {
        return "identity:route:session:" + sessionId;
    }

    //After a shard move: refresh tokens issued before it still name the old shard (CP-PROFILE-U02)
    public void putMovedSession(UUID sessionId, short shardId, Duration ttl) {
        try {
            redis.opsForValue().set(sessionKey(sessionId), Short.toString(shardId), ttl);
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, moved session not cached: {}", e.getClass().getSimpleName());
        }
    }

    public Optional<Short> findMovedSession(UUID sessionId) {
        try {
            String value = redis.opsForValue().get(sessionKey(sessionId));
            return value == null ? Optional.empty() : Optional.of(Short.valueOf(value));
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, moved session not found: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }
}
