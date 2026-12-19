package vn.rmit.roomscanner.cp.identity.service;

import java.util.Optional;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;

@Service
public class RouteRecovery {
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final IdentitySettings settings;
    private final AccountMigrationService migration;

    public RouteRecovery(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, IdentitySettings settings, AccountMigrationService migration) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.settings = settings;
        this.migration = migration;
    }

    //The route if login and profile edits can use it. A MIGRATING route older than the timeout belongs to a
    //move that stopped (M2-22 review P2): it is finished or undone first. A newer one is still running.
    public Optional<DirectoryRoute> settleMigration(DirectoryRoute route) {
        if (route.isActive()) {
            return Optional.of(route);
        }
        if (!route.isMigrating()) {
            return Optional.empty();
        }
        directory.findStaleMigration(route.userId(), AccountMigrationService.STALE_AFTER).ifPresent(migration::recover);
        return directory.findRoute(route.userId()).filter(DirectoryRoute::isActive);
    }

    //The shard that holds the route's account, or empty if there is no account behind the route yet.
    //Never releases a route: the writer may still be running (review P1).
    public Optional<Short> resolveShard(DirectoryRoute route) {
        if (route.isActive()) {
            return Optional.of(route.shardId());
        }
        if (route.isMigrating()) {
            return settleMigration(route).map(DirectoryRoute::shardId);
        }
        if (!route.isPending()) {
            return Optional.empty();
        }
        if (accounts.exists(shards.get(route.shardId()), route.userId())) {
            directory.markActive(route.userId());
            return Optional.of(route.shardId());
        }
        return Optional.empty();
    }

    //Called when registration hits a duplicate email or phone.
    //Finishes PENDING routes whose account exists and releases abandoned ones.
    //Returns true if anything was released, which means registration may try to reserve again.
    public boolean releaseAbandoned(String emailNormalized, String phoneE164) {
        boolean released = false;
        for (DirectoryRoute route : directory.findPendingRoutes(emailNormalized, phoneE164)) {
            if (releaseIfAbandoned(route)) {
                released = true;
            }
        }
        return released;
    }

    public boolean releaseIfAbandoned(DirectoryRoute route) {
        AccountShard shard = shards.get(route.shardId());
        if (accounts.exists(shard, route.userId())) {
            directory.markActive(route.userId());
            return false;
        }
        if (!directory.isStalePending(route.userId(), settings.pendingRouteTimeout())) {
            return false;
        }
        // Waits for an open writer. If the writer commits, its claim wins and the route is finished instead.
        if (!accounts.claimUserId(shard, route.userId(), "CLEANUP")) {
            if (accounts.exists(shard, route.userId())) {
                directory.markActive(route.userId());
                return false;
            }
            // An earlier cleanup committed its claim, then stopped before deleting the route (review P2).
            // A CLEANUP claim means the writer can never commit, so finishing the release is safe.
            // A REGISTRATION claim is left alone.
            if (!accounts.findClaimOwner(shard, route.userId()).filter("CLEANUP"::equals).isPresent()) {
                return false;
            }
        }
        return directory.deleteAbandonedPending(route.userId(), settings.pendingRouteTimeout());
    }
}
