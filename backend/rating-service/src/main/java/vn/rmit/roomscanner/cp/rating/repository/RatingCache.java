package vn.rmit.roomscanner.cp.rating.repository;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/** One expiring hash per provider. DEL invalidates statistics and every cached review page at once. */
@Component
public class RatingCache {
    private static final Logger log = LoggerFactory.getLogger(RatingCache.class);
    private static final DefaultRedisScript<String> GENERATION = new DefaultRedisScript<>("""
            if redis.call('HSETNX', KEYS[1], 'generation', ARGV[1]) == 1 then
                redis.call('EXPIRE', KEYS[1], 60)
            end
            return redis.call('HGET', KEYS[1], 'generation')
            """, String.class);
    // A write may invalidate the hash while a reader queries PostgreSQL. Never resurrect the old generation.
    private static final DefaultRedisScript<Long> FILL = new DefaultRedisScript<>("""
            if redis.call('HGET', KEYS[1], 'generation') == ARGV[1]
                    and (ARGV[2] == 'stats' or redis.call('HLEN', KEYS[1]) < 65
                         or redis.call('HEXISTS', KEYS[1], ARGV[2]) == 1) then
                return redis.call('HSET', KEYS[1], ARGV[2], ARGV[3])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final ObjectMapper json;
    private final ReviewShards shards;

    public RatingCache(StringRedisTemplate redis, ObjectMapper json, ReviewShards shards) {
        this.redis = redis;
        this.json = json;
        this.shards = shards;
    }

    private static String key(String platform, String provider) {
        var encoder = Base64.getUrlEncoder().withoutPadding();
        return "cp:rating:v2:" + encoder.encodeToString(platform.getBytes(StandardCharsets.UTF_8))
                + ":" + encoder.encodeToString(provider.getBytes(StandardCharsets.UTF_8));
    }

    public <T> T read(String platform, String provider, String field, Class<T> type, Supplier<T> load) {
        String key = key(platform, provider);
        // Read before loading any data. Even if DEL fails, a late fill keeps its old revision.
        // A shard failure must propagate rather than serve an unverifiable cache hit.
        String prefix = shards.revision(platform, provider) + ":";
        String generation;
        try {
            String cached = redis.<String, String>opsForHash().get(key, field);
            if (cached != null && cached.startsWith(prefix)) return json.readValue(cached.substring(prefix.length()), type);
            generation = redis.execute(GENERATION, List.of(key), UUID.randomUUID().toString());
        } catch (DataAccessException | JsonProcessingException ex) {
            log.warn("Rating cache unavailable, reading the provider shard");
            return load.get();
        }
        T value = load.get();
        try {
            redis.execute(FILL, List.of(key), generation, field, prefix + json.writeValueAsString(value));
        } catch (DataAccessException | JsonProcessingException ex) {
            log.warn("Could not cache rating result");
        }
        return value;
    }

    public void evict(String platform, String provider) {
        try {
            redis.delete(key(platform, provider));
        } catch (DataAccessException ex) {
            log.warn("Rating cache eviction failed, existing entries will expire");
        }
    }
}
