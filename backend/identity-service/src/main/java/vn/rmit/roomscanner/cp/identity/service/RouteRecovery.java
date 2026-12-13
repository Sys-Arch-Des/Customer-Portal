package vn.rmit.roomscanner.cp.identity.service;

import java.util.Optional;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;

@Service
public class RouteRecovery {
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final IdentitySettings settings;

    public RouteRecovery(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, IdentitySettings settings) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.settings = settings;
    }

    //The shard that holds the route's account, or empty if there is no account behind the route yet
    public Optional<Short> resolveShard(DirectoryRoute route) {
        if (route.isActive()) {
            return Optional.of(route.shardId());
        }
        if (!route.isPending()) {
            return Optional.empty();   // MIGRATING belongs to M2-22
        }
        if (accounts.exists(shards.get(route.shardId()), route.userId())) {
            directory.markActive(route.userId());
            return Optional.of(route.shardId());
        }
        directory.deleteAbandonedPending(route.userId(), settings.pendingRouteTimeout());
        return Optional.empty();
    }

    //Called when registration hits a duplicate email or phone
    //Finishes PENDING routes whose account exists and releases abandoned ones
    //Returns true if anything was released, which means registration may try to reserve again
    public boolean releaseAbandoned(String emailNormalized, String phoneE164) {
        boolean released = false;
        for (DirectoryRoute route : directory.findPendingRoutes(emailNormalized, phoneE164)) {
            if (accounts.exists(shards.get(route.shardId()), route.userId())) {
                directory.markActive(route.userId());
            } else if (directory.deleteAbandonedPending(route.userId(), settings.pendingRouteTimeout())) {
                released = true;
            }
        }
        return released;
    }
}
