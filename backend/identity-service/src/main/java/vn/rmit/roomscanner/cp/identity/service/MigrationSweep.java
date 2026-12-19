package vn.rmit.roomscanner.cp.identity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.domain.MigrationState;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;

@Component
public class MigrationSweep {
    private static final Logger log = LoggerFactory.getLogger(MigrationSweep.class);
    private final AccountDirectoryRepository directory;
    private final AccountMigrationService migration;
    private final IdentitySettings settings;

    public MigrationSweep(AccountDirectoryRepository directory, AccountMigrationService migration,
            IdentitySettings settings) {
        this.directory = directory;
        this.migration = migration;
        this.settings = settings;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 60_000)
    public void recoverStaleMoves() {
        try {
            for (MigrationState state : directory.findStaleMigrations(settings.pendingRouteTimeout())) {
                try {
                    migration.recover(state);
                } catch (RuntimeException e) {
                    log.warn("Could not recover the shard move for {}: {}", state.userId(),
                            e.getClass().getSimpleName());
                }
            }
        } catch (RuntimeException e) {
            log.warn("Shard move sweep skipped: {}", e.getClass().getSimpleName());
        }
    }
}
