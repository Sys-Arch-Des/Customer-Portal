package vn.rmit.roomscanner.cp.identity.service;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.domain.StoredToken;
import vn.rmit.roomscanner.cp.identity.dto.ActivateResponse;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;

@Service
public class ActivationService {
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final RouteRecovery recovery;
    private final Clock clock = Clock.systemUTC();

    public ActivationService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, RouteRecovery recovery) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.recovery = recovery;
    }

    public ActivateResponse activate(String rawToken) {
        UUID userId = ActivationTokens.userIdOf(rawToken).orElseThrow(ActivationService::invalidToken);
        DirectoryRoute route = directory.findRoute(userId).orElseThrow(ActivationService::invalidToken);
        short shardId = recovery.resolveShard(route).orElseThrow(ActivationService::invalidToken);
        AccountShard shard = shards.get(shardId);
        byte[] hash = ActivationTokens.hash(rawToken);
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);   // the precision Postgres keeps

        shard.transaction().executeWithoutResult(status -> {
            StoredToken token = accounts.lockActivationToken(shard, userId, hash)
                    .orElseThrow(ActivationService::invalidToken);
            if (token.usedAt() != null) {
                throw ApiException.of(HttpStatus.CONFLICT, "ACTIVATION_TOKEN_ALREADY_USED",
                        "This activation link was already used. You can log in.");
            }
            if (token.expiresAt().toInstant().isBefore(now)) {
                throw ApiException.of(HttpStatus.BAD_REQUEST, "ACTIVATION_TOKEN_EXPIRED",
                        "This activation link has expired. Request a new one.");
            }
            if (!accounts.activate(shard, userId, now)) {
                throw ApiException.of(HttpStatus.CONFLICT, "ACCOUNT_NOT_PENDING_ACTIVATION",
                        "This account can no longer be activated. Contact support.");
            }
            accounts.markTokenUsed(shard, token.tokenId(), now);
        });
        return new ActivateResponse(userId.toString(), "ACTIVE", now);
    }

    private static ApiException invalidToken() {
        return ApiException.of(HttpStatus.BAD_REQUEST, "ACTIVATION_TOKEN_INVALID", "This activation link is not valid.");
    }
}
