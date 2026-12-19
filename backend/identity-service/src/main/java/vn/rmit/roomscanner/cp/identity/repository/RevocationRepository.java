package vn.rmit.roomscanner.cp.identity.repository;

import java.time.Duration;
import java.util.UUID;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RevocationRepository implements DisposableBean{
    private final LettuceConnectionFactory factory;
    private final StringRedisTemplate redis;

    public RevocationRepository(@Value("${cp.revocation-redis.host}") String host,
            @Value("${cp.revocation-redis.port}") int port) {
        this.factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port));
        this.factory.afterPropertiesSet();
        this.factory.start();
        this.redis = new StringRedisTemplate(factory);
    }

    public static String sessionKey(UUID sessionId) {
        return "revoked:sid:" + sessionId;
    }

    public void revoke(UUID sessionId, Duration remaining) {
        if (remaining.isNegative() || remaining.isZero()) {
            return; //already expired: the exp check rejects it
        }
        redis.opsForValue().set(sessionKey(sessionId), "1", remaining);
    }

    public boolean isRevoked(UUID sessionId) {
        return Boolean.TRUE.equals(redis.hasKey(sessionKey(sessionId)));
    }

    @Override
    public void destroy() {
        factory.destroy();
    }
}
