package vn.rmit.roomscanner.cp.identity.service;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.dto.CustomerProfileResponse;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;

@Service
public class CustomerProfileService {
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;

    public CustomerProfileService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
    }

    //Reads only the account's own shard, found through the directory
    public CustomerProfileResponse me(AccessTokens.Claims claims) {
        return directory.findRoute(claims.userId())
                .flatMap(route -> accounts.findProfile(shards.get(route.shardId()), claims.userId()))
                .map(CustomerProfileResponse::of)
                .orElseThrow(AccessTokenGuard::unauthenticated);
    }
}