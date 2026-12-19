package vn.rmit.roomscanner.cp.messaging.autoconfigure;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Applies {@code classpath:db/messaging} (outbox and inbox tables) with its own Flyway history table.
 *
 * <p>Keeping the library's versions out of the service's {@code flyway_schema_history} means a later library
 * migration never collides with, or is ordered before, a service's own V2, V3 ... It runs after all singletons are
 * created (so after the service's own Flyway) and before the outbox relay and Kafka listeners start.
 */
public final class CpMessagingSchemaMigrator implements SmartInitializingSingleton {

    public static final String HISTORY_TABLE = "flyway_schema_history_cp_messaging";

    private final DataSource dataSource;

    public CpMessagingSchemaMigrator(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @Override
    public void afterSingletonsInstantiated() {
        Flyway.configure()
                .dataSource(dataSource)
                .locations("classpath:db/messaging")
                .table(HISTORY_TABLE)
                // The service's own tables already exist; start the library history at 0 and apply V1 on top.
                .baselineOnMigrate(true)
                .baselineVersion("0")
                .load()
                .migrate();
    }
}
