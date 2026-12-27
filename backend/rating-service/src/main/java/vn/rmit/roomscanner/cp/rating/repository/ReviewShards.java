package vn.rmit.roomscanner.cp.rating.repository;

import java.util.ArrayList;
import java.util.List;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.context.SmartLifecycle;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariDataSource;

import vn.rmit.roomscanner.cp.messaging.autoconfigure.CpKafkaClients;
import vn.rmit.roomscanner.cp.messaging.autoconfigure.CpMessagingProperties;
import vn.rmit.roomscanner.cp.messaging.autoconfigure.CpMessagingSchemaMigrator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxRelay;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxRelayScheduler;
import vn.rmit.roomscanner.cp.rating.domain.ReviewException;

@Component
@DependsOnDatabaseInitialization
public class ReviewShards implements DisposableBean, SmartLifecycle {
    private final List<OutboxRelayScheduler> relays = new ArrayList<>();
    private final JdbcClient directory;
    private final List<HikariDataSource> pools = List.of(new HikariDataSource(), new HikariDataSource());
    private final List<Shard> shards = new ArrayList<>();

    public ReviewShards(JdbcClient directory, CpKafkaClients kafka, CpMessagingProperties messaging,
            @Value("${spring.datasource.username}") String username,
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
                // V6 backfills into this shard's outbox, so the messaging schema must already exist.
                new CpMessagingSchemaMigrator(pool).afterSingletonsInstantiated();
                Flyway.configure().dataSource(pool).locations("classpath:db/shard")
                        .baselineOnMigrate(true).baselineVersion("0")
                        .javaMigrations(new V3__BackfillReviewLocator(directory, i + 1),
                                new V4__BackfillLocatorProviders(directory, i + 1)).load().migrate();
                var transaction = new TransactionTemplate(new JdbcTransactionManager(pool));
                shards.add(new Shard(i + 1, JdbcClient.create(pool), transaction));
                var outbox = messaging.getOutbox();
                if (outbox.isRelayEnabled()) {
                    var relay = new OutboxRelay(new JdbcTemplate(pool), transaction, kafka.template(),
                            outbox.getBatchSize(), outbox.getSendTimeout());
                    relays.add(new OutboxRelayScheduler(relay, outbox.getPollInterval()));
                }
            }
        } catch (RuntimeException failure) {
            destroy();
            throw failure;
        }
    }

    public record Shard(int id, JdbcClient db, TransactionTemplate transaction) {}

    public List<Shard> forCustomer(String customer) {
        return directory.sql("SELECT DISTINCT shard_id FROM review_locator WHERE customer_id = ?")
                .param(customer).query(Integer.class).list().stream().map(this::shard).toList();
    }

    private Shard shard(int id) {
        return shards.get(id - 1);
    }

    public void locate(String id, String customer, int shard, String platform, String provider) {
        int added = directory.sql("""
                INSERT INTO review_locator (review_id, customer_id, shard_id, platform_id, provider_id)
                SELECT ?, ?, shard_id, platform_id, provider_id FROM provider_review_shard
                WHERE shard_id = ? AND platform_id = ? AND provider_id = ?
                """).params(id, customer, shard, platform, provider).update();
        if (added != 1) throw new ReviewException(503, "SERVICE_UNAVAILABLE", "Review route unavailable.");
    }

    public boolean removeLocator(String id, String customer) {
        return directory.sql("DELETE FROM review_locator WHERE review_id = ? AND customer_id = ?")
                .params(id, customer).update() == 1;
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

    public long revision(String platform, String provider) {
        return provider(platform, provider).db().sql("""
                SELECT revision FROM provider_review_revision WHERE platform_id = ? AND provider_id = ?
                """).params(platform, provider).query(Long.class).optional().orElse(0L);
    }

    // The opaque ID carries the original shard for owner-scoped edits and archives.
    public Shard review(String id) {
        if (id.startsWith("rev-1-")) return shard(1);
        if (id.startsWith("rev-2-")) return shard(2);
        throw ReviewException.notFound();
    }

    @Override
    public void start() {
        relays.forEach(OutboxRelayScheduler::start);
    }

    @Override
    public boolean isRunning() {
        return relays.stream().anyMatch(OutboxRelayScheduler::isRunning);
    }

    @Override
    public void stop() {
        relays.forEach(OutboxRelayScheduler::stop);
    }

    @Override
    public void destroy() {
        stop();
        pools.forEach(HikariDataSource::close);
    }
}
