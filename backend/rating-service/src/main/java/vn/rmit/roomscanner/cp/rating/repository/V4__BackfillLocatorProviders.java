package vn.rmit.roomscanner.cp.rating.repository;

import java.sql.SQLException;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Replay-safe directory updates. Only the original shard knows the provider for a V3 locator. */
public class V4__BackfillLocatorProviders extends BaseJavaMigration {
    private final JdbcClient directory;
    private final int shard;

    public V4__BackfillLocatorProviders(JdbcClient directory, int shard) {
        this.directory = directory;
        this.shard = shard;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        try (var statement = context.getConnection().createStatement()) {
            statement.setFetchSize(500);
            try (var rows = statement.executeQuery("""
                    SELECT review_id, customer_id, platform_id, provider_id FROM review_record
                    """)) {
                while (rows.next()) {
                    String platform = rows.getString("platform_id");
                    String provider = rows.getString("provider_id");
                    directory.sql("""
                            INSERT INTO provider_review_shard (platform_id, provider_id, shard_id)
                            VALUES (?, ?, ?) ON CONFLICT DO NOTHING
                            """).params(platform, provider, shard).update();
                    int matched = directory.sql("""
                            UPDATE review_locator l SET platform_code = p.platform_id, pp_provider_id = p.provider_id
                            FROM provider_review_shard p
                            WHERE l.review_id = ? AND l.customer_id = ? AND l.shard_id = ?
                              AND p.platform_id = ? AND p.provider_id = ? AND p.shard_id = l.shard_id
                            """).params(rows.getString("review_id"), rows.getString("customer_id"),
                                    shard, platform, provider).update();
                    if (matched != 1) throw new SQLException("Missing locator or conflicting provider route on shard " + shard);
                }
            }
        }
    }
}
