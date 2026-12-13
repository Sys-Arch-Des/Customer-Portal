package vn.rmit.roomscanner.cp.identity.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.IdentitySettings;
import vn.rmit.roomscanner.cp.identity.domain.AccountForActivation;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.UserAccountRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;

@Service
public class ResendActivationService {
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final UserAccountRepository accounts;
    private final RouteRecovery recovery;
    private final ActivationEmailSender emailSender;
    private final IdentitySettings settings;
    private final Clock clock = Clock.systemUTC();

    public ResendActivationService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            UserAccountRepository accounts, RouteRecovery recovery, ActivationEmailSender emailSender,
            IdentitySettings settings) {
        this.directory = directory;
        this.shards = shards;
        this.accounts = accounts;
        this.recovery = recovery;
        this.emailSender = emailSender;
        this.settings = settings;
    }

    public void resend(String rawEmail) {
        Optional<DirectoryRoute> route = directory.findRouteByEmail(IdentityFormats.normalizeEmail(rawEmail));
        if (route.isEmpty()) {
            return;
        }
        Optional<Short> shardId = recovery.resolveShard(route.get());
        if (shardId.isEmpty()) {
            return;
        }
        AccountShard shard = shards.get(shardId.get());
        UUID userId = route.get().userId();
        Optional<AccountForActivation> account = accounts.findAccount(shard, userId);
        if (account.isEmpty() || !account.get().isPendingActivation()) {
            return;
        }
        if (accounts.hasRecentActivationToken(shard, userId, settings.activationResendInterval())) {
            return;
        }
        ActivationTokens.Issued token = ActivationTokens.issue(userId);
        Instant expiresAt = clock.instant().plus(settings.activationTtl());
        shard.transaction().executeWithoutResult(status -> {
            accounts.deleteUnusedActivationTokens(shard, userId);
            accounts.insertActivationToken(shard, token.tokenId(), userId, token.hash(), expiresAt);
        });
        emailSender.send(account.get().email(), token);
    }
}
