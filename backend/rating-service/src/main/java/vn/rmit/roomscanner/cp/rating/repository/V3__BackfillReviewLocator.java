package vn.rmit.roomscanner.cp.rating.repository;

import java.sql.SQLException;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Runs once per shard after the physical archive migration. Directory writes are replay-safe. */
public class V3__BackfillReviewLocator extends BaseJavaMigration {
    private final JdbcClient directory;
    private final int shard;

    public V3__BackfillReviewLocator(JdbcClient directory, int shard) {
        this.directory = directory;
        this.shard = shard;
    }

    @Override
    public void migrate(Context context) throws SQLException {
        try (var statement = context.getConnection().createStatement()) {
            statement.setFetchSize(500);
            try (var rows = statement.executeQuery("SELECT review_id, customer_id FROM review_record")) {
                while (rows.next()) {
                    directory.sql("""
                            INSERT INTO review_locator (review_id, customer_id, shard_id)
                            VALUES (?, ?, ?) ON CONFLICT (review_id) DO NOTHING
                            """).params(rows.getString(1), rows.getString(2), shard).update();
                }
            }
        }
    }
}
