package vn.rmit.roomscanner.cp.identity.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.identity.domain.MigrationState;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;

//M2-22 review P2: finishes or undoes shard moves that stopped, even for a customer who never signs in again
@Component
public class MigrationSweep {
    private static final Logger log = LoggerFactory.getLogger(MigrationSweep.class);
    private final AccountDirectoryRepository directory;
    private final AccountMigrationService migration;

    public MigrationSweep(AccountDirectoryRepository directory, AccountMigrationService migration) {
        this.directory = directory;
        this.migration = migration;
    }

    @Scheduled(initialDelay = 60_000, fixedDelay = 30_000)
    public void recoverStaleMoves() {
        try {
            for (MigrationState state : directory.findStaleMigrations(AccountMigrationService.STALE_AFTER)) {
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