package vn.rmit.roomscanner.cp.gateway.auth;

import java.time.Duration;

import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public class RedisRevocationCheck implements RevocationCheck, DisposableBean {
    private final LettuceConnectionFactory factory;
    private final ReactiveStringRedisTemplate redis;

    public RedisRevocationCheck(@Value("${cp.revocation-redis.host}") String host,
            @Value("${cp.revocation-redis.port}") int port) {
        LettuceClientConfiguration client = LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofMillis(500))
                .build();
        this.factory = new LettuceConnectionFactory(new RedisStandaloneConfiguration(host, port), client);
        this.factory.afterPropertiesSet();
        this.factory.start();
        this.redis = new ReactiveStringRedisTemplate(factory);
    }

    @Override
    public Mono<Boolean> isRevoked(String sessionId) {
        return redis.hasKey("revoked:sid:" + sessionId);
    }

    @Override
    public void destroy() {
        factory.destroy();
    }
}
