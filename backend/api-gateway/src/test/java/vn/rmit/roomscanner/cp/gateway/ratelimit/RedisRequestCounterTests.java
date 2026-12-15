package vn.rmit.roomscanner.cp.gateway.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

@Testcontainers
class RedisRequestCounterTests {

    private static final Duration TTL = Duration.ofSeconds(120);

    @Container
    static final GenericContainer<?> redis = new GenericContainer<>(DockerImageName.parse("redis:7-alpine"))
            .withExposedPorts(6379);

    private static LettuceConnectionFactory factory;
    private static ReactiveStringRedisTemplate template;
    private static RedisRequestCounter counter;

    @BeforeAll
    static void connect() {
        factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(redis.getHost(), redis.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        template = new ReactiveStringRedisTemplate(factory);
        counter = new RedisRequestCounter(template);
    }

    @AfterAll
    static void disconnect() {
        factory.destroy();
    }

    private static long ttlSeconds(String key) throws Exception {
        return Long.parseLong(redis.execInContainer("redis-cli", "TTL", key).getStdout().trim());
    }

    @Test
    void firstIncrementCountsOneAndSetsTheExpiry() throws Exception {
        assertThat(counter.increment("cp:ratelimit:test:fresh", TTL).block()).isEqualTo(1L);
        assertThat(ttlSeconds("cp:ratelimit:test:fresh")).isBetween(1L, 120L);
    }

    @Test
    void laterIncrementsKeepCountingAndKeepTheExpiry() throws Exception {
        counter.increment("cp:ratelimit:test:many", TTL).block();
        counter.increment("cp:ratelimit:test:many", TTL).block();
        assertThat(counter.increment("cp:ratelimit:test:many", TTL).block()).isEqualTo(3L);
        assertThat(ttlSeconds("cp:ratelimit:test:many")).isBetween(1L, 120L);
    }

    @Test
    void aCounterLeftWithoutExpiryGetsOneOnTheNextIncrement() throws Exception {
        // What a first INCR that landed after the client timed out leaves behind: a count and no expiry
        template.opsForValue().set("cp:ratelimit:test:orphan", "1").block();
        assertThat(ttlSeconds("cp:ratelimit:test:orphan")).isEqualTo(-1L);

        assertThat(counter.increment("cp:ratelimit:test:orphan", TTL).block()).isEqualTo(2L);
        assertThat(ttlSeconds("cp:ratelimit:test:orphan")).isBetween(1L, 120L);
    }
}