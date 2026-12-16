package vn.rmit.roomscanner.cp.rating.repository;

import java.util.List;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import com.zaxxer.hikari.HikariDataSource;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;

@Component
public class ReviewShards implements DisposableBean {
    private final JdbcClient directory;
    private final List<HikariDataSource> pools = List.of(new HikariDataSource(), new HikariDataSource());

    public ReviewShards(JdbcClient directory, @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password,
            @Value("${cp.review-shards.REVIEW_SHARD_1_DSN}") String first,
            @Value("${cp.review-shards.REVIEW_SHARD_2_DSN}") String second) {
        this.directory = directory;
        try {
            for (int i = 0; i < pools.size(); i++) {
                var pool = pools.get(i);
                pool.setJdbcUrl(i == 0 ? first : second);
                pool.setUsername(username);
                pool.setPassword(password);
                pool.setMaximumPoolSize(5);
                Flyway.configure().dataSource(pool).locations("classpath:db/shard").load().migrate();
            }
        } catch (RuntimeException failure) {
            destroy();
            throw failure;
        }
    }

    public record Shard(int id, JdbcClient db) {}

    public List<Shard> all() {
        return List.of(shard(1), shard(2));
    }

    private Shard shard(int id) {
        return new Shard(id, JdbcClient.create(pools.get(id - 1)));
    }

    public Shard provider(String platform, String provider) {
        var lookup = directory.sql("""
                SELECT shard_id FROM provider_review_shard WHERE platform_id = ? AND provider_id = ?
                """).params(platform, provider).query(Integer.class);
        int id = lookup.optional().orElseGet(() -> {
            // Hash only on first assignment. A concurrent insert or pre-provisioned route always wins.
            int candidate = 1 + Math.floorMod(java.util.Objects.hash(platform, provider), pools.size());
            directory.sql("""
                    INSERT INTO provider_review_shard(platform_id, provider_id, shard_id)
                    VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                    """).params(platform, provider, candidate).update();
            return lookup.single();
        });
        return shard(id);
    }

    // The opaque ID carries the original shard so edits never need a distributed locator write.
    public Shard review(String id) {
        if (id.startsWith("rev-1-")) return shard(1);
        if (id.startsWith("rev-2-")) return shard(2);
        throw ReviewException.notFound();
    }

    @Override
    public void destroy() {
        pools.forEach(HikariDataSource::close);
    }
}
