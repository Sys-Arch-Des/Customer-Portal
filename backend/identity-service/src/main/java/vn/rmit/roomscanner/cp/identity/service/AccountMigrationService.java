package vn.rmit.roomscanner.cp.identity.service;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.domain.AccountSnapshot;
import vn.rmit.roomscanner.cp.identity.domain.ProfileChanges;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountMigrationRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;

@Service
public class AccountMigrationService {
    private static final Logger log = LoggerFactory.getLogger(AccountMigrationService.class);
    private final AccountDirectoryRepository directory;
    private final AccountShardRegistry shards;
    private final AccountMigrationRepository migrations;
    private final RoutingCacheRepository routingCache;
    private final Duration refreshTtl;

    public AccountMigrationService(AccountDirectoryRepository directory, AccountShardRegistry shards,
            AccountMigrationRepository migrations, RoutingCacheRepository routingCache, SessionSettings settings) {
        this.directory = directory;
        this.shards = shards;
        this.migrations = migrations;
        this.routingCache = routingCache;
        this.refreshTtl = settings.session().refreshTtl();
    }

    //Throws DuplicateIdentifierException if another account owns the new phone
    public void migrate(UUID userId, String email, short fromShardId, short toShardId, String oldPhoneE164,
            ProfileChanges changes) {
        String emailNormalized = IdentityFormats.normalizeEmail(email);
        routingCache.evictEmailRoute(emailNormalized);
        if (!directory.beginMigration(userId, fromShardId, changes.phoneDialCode() + changes.phoneNumber())) {
            throw ApiException.unavailable("Your account is being updated. Try again in a moment.");
        }

        AccountShard source = shards.get(fromShardId);
        AccountShard target = shards.get(toShardId);
        AtomicBoolean copied = new AtomicBoolean(false);
        AtomicBoolean switched = new AtomicBoolean(false);
        AtomicReference<AccountSnapshot> moved = new AtomicReference<>();
        try {
            // The source transaction stays open until the end, so its row lock holds off login and refresh
            source.transaction().executeWithoutResult(status -> {
                AccountSnapshot snapshot = migrations.lockSnapshot(source, userId)
                        .orElseThrow(AccessTokenGuard::unauthenticated);
                AccountSnapshot edited = withChanges(snapshot, changes);
                target.transaction().executeWithoutResult(t -> migrations.insertSnapshot(target, edited));
                copied.set(true);
                if (!directory.finishMigration(userId, toShardId)) {
                    throw new IllegalStateException("Route left MIGRATING during the move");
                }
                switched.set(true);
                moved.set(edited);
                migrations.deleteFromShard(source, userId);
            });
        } catch (RuntimeException failure) {
            if (switched.get()) {
                // The directory already points to the target shard, so the account works. Only the old copy is left.
                log.error("Account {} moved to shard {}, but its old copy on shard {} was not removed: {}", userId,
                        toShardId, fromShardId, failure.getClass().getSimpleName());
            } else {
                rollBack(userId, target, copied.get(), oldPhoneE164);
                if (failure instanceof ApiException apiException) {
                    throw apiException;
                }
                log.warn("Shard move for {} failed: {}", userId, failure.getClass().getSimpleName());
                throw ApiException.unavailable("Could not save. Your account was not changed.");
            }
        }

        routingCache.putEmailRoute(emailNormalized, toShardId);
        // Refresh tokens issued before the move still name the old shard (SessionService follows this entry)
        moved.get().sessions().stream()
                .filter(session -> session.get("revoked_at") == null)
                .forEach(session -> routingCache.putMovedSession((UUID) session.get("session_id"), toShardId,
                        refreshTtl));
    }

    private void rollBack(UUID userId, AccountShard target, boolean copied, String oldPhoneE164) {
        try {
            if (copied) {
                target.transaction().executeWithoutResult(t -> migrations.deleteFromShard(target, userId));
            }
            directory.abortMigration(userId, oldPhoneE164);
        } catch (RuntimeException rollbackFailure) {
            log.error("Could not roll back the shard move for {}; the route may still be MIGRATING: {}", userId,
                    rollbackFailure.getClass().getSimpleName());
        }
    }

    //The copy carries the accepted edit, so the target shard holds the saved account straight away (U01)
    private static AccountSnapshot withChanges(AccountSnapshot snapshot, ProfileChanges changes) {
        Map<String, Object> account = new LinkedHashMap<>(snapshot.account());
        account.put("phone_dial_code", changes.phoneDialCode());
        account.put("phone_number", changes.phoneNumber());
        account.put("country_of_residence", changes.countryOfResidence());
        account.put("birthday", changes.birthday());
        if (!changes.keepPassport()) {
            account.put("passport_ciphertext", changes.passportCiphertext());
        }
        account.put("version", ((Number) account.get("version")).longValue() + 1);
        account.put("updated_at", OffsetDateTime.now(ZoneOffset.UTC));
        return new AccountSnapshot(account, snapshot.sessions(), snapshot.tokens(), snapshot.loginFailures(),
                snapshot.registrationClaim());
    }
}
