package vn.rmit.roomscanner.cp.identity.repository;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

@Repository
public class LoginAttemptRepository {
    private static final Logger log = LoggerFactory.getLogger(LoginAttemptRepository.class);

    private static final RedisScript<Long> RECORD_FAILURE = new DefaultRedisScript<>("""
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', ARGV[1])
            redis.call('ZADD', KEYS[1], ARGV[2], ARGV[3])
            redis.call('PEXPIRE', KEYS[1], ARGV[4])
            return redis.call('ZCARD', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;

    public LoginAttemptRepository(StringRedisTemplate redis) {
        this.redis = redis;
    }

    static String failureKey(String identifier) {
        return "identity:login-fail:id:" + identifier;
    }

    static String lockKey(String identifier) {
        return "identity:login-lock:id:" + identifier;
    }

    public long recordFailure(String identifier, Instant now, Duration window) {
        try {
            Long count = redis.execute(RECORD_FAILURE, List.of(failureKey(identifier)),
                    Long.toString(now.minus(window).toEpochMilli()),
                    Long.toString(now.toEpochMilli()),
                    UUID.randomUUID().toString(),
                    Long.toString(window.toMillis()));
            return count == null ? 0 : count;
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, identifier failure not counted: {}", e.getClass().getSimpleName());
            return 0;
        }
    }

    public void lock(String identifier, Instant now, Instant lockedUntil) {
        try {
            redis.opsForValue().set(lockKey(identifier), Long.toString(lockedUntil.toEpochMilli()),
                    Duration.between(now, lockedUntil));
            redis.delete(failureKey(identifier));
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, identifier lock not stored: {}", e.getClass().getSimpleName());
        }
    }

    public Optional<Instant> lockedUntil(String identifier, Instant now) {
        try {
            String value = redis.opsForValue().get(lockKey(identifier));
            if (value == null) {
                return Optional.empty();
            }
            Instant until = Instant.ofEpochMilli(Long.parseLong(value));
            return until.isAfter(now) ? Optional.of(until) : Optional.empty();
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, identifier lock not checked: {}", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    //After a successful login
    public void clear(String identifier) {
        try {
            redis.delete(List.of(failureKey(identifier), lockKey(identifier)));
        } catch (RuntimeException e) {
            log.warn("Routing Redis unavailable, identifier counter not cleared: {}", e.getClass().getSimpleName());
        }
    }
}
