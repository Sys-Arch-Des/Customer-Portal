package vn.rmit.roomscanner.cp.identity.service;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;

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
    private static final Logger log = LoggerFactory.getLogger(ResendActivationService.class);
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
        ActivationTokens.Issued token = ActivationTokens.issue(userId);
        Instant expiresAt = clock.instant().plus(settings.activationTtl());

        // The row lock makes the status and cooldown checks and the insert one step (review P2).
        Optional<String> email = shard.transaction().execute(status -> {
            Optional<AccountForActivation> account = accounts.lockAccount(shard, userId);
            if (account.isEmpty() || !account.get().isPendingActivation()
                    || accounts.hasRecentActivationToken(shard, userId, settings.activationResendInterval())) {
                return Optional.<String>empty();
            }
            accounts.insertActivationToken(shard, token.tokenId(), userId, token.hash(), expiresAt);
            return Optional.of(account.get().email());
        });
        if (email.isEmpty()) {
            return;
        }

        // Old links are removed only once the new one is out; a failed send keeps the old link (review P2).
        boolean sent = emailSender.send(email.get(), token);
        try {
            if (sent) {
                accounts.deleteOtherUnusedActivationTokens(shard, userId, token.tokenId());
            } else {
                accounts.deleteActivationToken(shard, token.tokenId());
            }
        } catch (DataAccessException e) {
            log.warn("Could not tidy activation tokens after a resend for {}", userId, e);
        }
    }
}
