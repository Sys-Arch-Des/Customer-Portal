package vn.rmit.roomscanner.cp.identity.repository;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import com.zaxxer.hikari.HikariDataSource;

@Component
public class AccountShardRegistry implements SmartInitializingSingleton, DisposableBean{
    private final JdbcClient directory;
    private final Environment environment;
    private final String username;
    private final String password;
    private final Map<Short, AccountShard> shards = new ConcurrentHashMap<>();
    private final List<HikariDataSource> pools = new ArrayList<>();

    public AccountShardRegistry(JdbcClient directory, Environment environment,
            @Value("${spring.datasource.username}") String username,
            @Value("${spring.datasource.password}") String password) {
        this.directory = directory;
        this.environment = environment;
        this.username = username;
        this.password = password;
    }

    @Override
    public void afterSingletonsInstantiated() {
        List<ShardRow> rows = directory
                .sql("SELECT shard_id, shard_name, dsn_secret_ref FROM account_shard ORDER BY shard_id")
                .query(ShardRow.class)
                .list();
        for (ShardRow row : rows) {
            String url = environment.getProperty("cp.account-shards." + row.dsnSecretRef());
            if (url == null || url.isBlank()) {
                throw new IllegalStateException("No JDBC URL configured for " + row.dsnSecretRef());
            }
            HikariDataSource pool = new HikariDataSource();
            pool.setPoolName("identity-" + row.shardName());
            pool.setJdbcUrl(url);
            pool.setUsername(username);
            pool.setPassword(password);
            pool.setMaximumPoolSize(5);
            pools.add(pool);

            Flyway.configure().dataSource(pool).locations("classpath:db/shard").load().migrate();

            shards.put(row.shardId(), new AccountShard(row.shardId(), row.shardName(), JdbcClient.create(pool),
                    new TransactionTemplate(new DataSourceTransactionManager(pool))));
        }
    }

    public AccountShard get(short shardId) {
        AccountShard shard = shards.get(shardId);
        if (shard == null) {
            throw new IllegalStateException("Unknown account shard " + shardId);
        }
        return shard;
    }

    public List<AccountShard> all() {
        return List.copyOf(shards.values());
    }

    @Override
    public void destroy() {
        pools.forEach(HikariDataSource::close);
    }

    public record ShardRow(short shardId, String shardName, String dsnSecretRef) {
    }
}
