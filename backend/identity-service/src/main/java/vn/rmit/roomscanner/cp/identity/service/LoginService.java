package vn.rmit.roomscanner.cp.identity.service;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.domain.LoginAccount;
import vn.rmit.roomscanner.cp.identity.dto.LoginRequest;
import vn.rmit.roomscanner.cp.identity.dto.LoginResponse;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.LoginAttemptRepository;
import vn.rmit.roomscanner.cp.identity.repository.LoginRepository;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;
import vn.rmit.roomscanner.cp.identity.validation.IdentityFormats;

@Service
public class LoginService {
    private final AccountDirectoryRepository directory;
    private final RoutingCacheRepository routingCache;
    private final AccountShardRegistry shards;
    private final LoginRepository logins;
    private final LoginAttemptRepository attempts;
    private final PasswordEncoder passwordEncoder;
    private final AccessTokens accessTokens;
    private final SessionSettings.Lockout lockout;
    private final Duration refreshTtl;
    private final String dummyHash;
    private final RouteRecovery recovery;

    public LoginService(AccountDirectoryRepository directory, RoutingCacheRepository routingCache,
            AccountShardRegistry shards, LoginRepository logins, LoginAttemptRepository attempts,
            PasswordEncoder passwordEncoder, AccessTokens accessTokens, SessionSettings settings,
            RouteRecovery recovery) {
        this.directory = directory;
        this.routingCache = routingCache;
        this.shards = shards;
        this.logins = logins;
        this.attempts = attempts;
        this.passwordEncoder = passwordEncoder;
        this.accessTokens = accessTokens;
        this.lockout = settings.lockout();
        this.refreshTtl = settings.session().refreshTtl();
        this.dummyHash = passwordEncoder.encode(UUID.randomUUID().toString());
        this.recovery = recovery;
    }

    public LoginResponse login(LoginRequest request) {
        Identifier identifier = Identifier.of(request.identifier());
        Instant now = Instant.now();

        Optional<Instant> identifierLock = attempts.lockedUntil(identifier.key(), now);
        if (identifierLock.isPresent()) {
            throw ApiException.locked(identifierLock.get());
        }

        Optional<Target> target = resolve(identifier);
        if (target.isPresent() && target.get().moving()) {
            throw movingAccount(request.password());
        }
        Outcome outcome;
        if (target.isEmpty()) {
            outcome = new Unknown(); //zero shard queries (CP-PBI-021-AC05)
        } else {
            AccountShard shard = shards.get(target.get().shardId());
            //Failures are committed here, before any error is thrown
            outcome = shard.transaction().execute(status -> attempt(shard, target.get(), request.password()));
        }

        if (outcome instanceof Unknown && target.isPresent() && target.get().email() != null) {
            // M2-22 review P3: a cached email route can still name the shard an account moved away from.
            // Drop it and ask the directory once, so email login does not fail for the whole cache TTL.
            routingCache.evictEmailRoute(identifier.email());
            Optional<Target> fresh = emailRoute(identifier.email());
            if (fresh.isPresent() && fresh.get().moving()) {
                throw movingAccount(request.password());
            }
            if (fresh.isPresent() && fresh.get().shardId() != target.get().shardId()) {
                Target retry = fresh.get();
                AccountShard shard = shards.get(retry.shardId());
                outcome = shard.transaction().execute(status -> attempt(shard, retry, request.password()));
            }
        }
        
        return switch (outcome) {
            case Success success -> {
                attempts.clear(identifier.key());
                yield success.response();
            }
            case NotActivated notActivated -> {
                attempts.clear(identifier.key());
                throw ApiException.of(HttpStatus.FORBIDDEN, "ACCOUNT_NOT_ACTIVATED",
                        "Activate your account before signing in.");
            }
            case Locked locked -> {
                passwordEncoder.matches(request.password(), dummyHash); //same cost as a real check
                throw identifierFailure(identifier.key(), now);
            }
            case NewlyLocked locked -> {
                attempts.lock(identifier.key(), now, locked.until());
                throw ApiException.locked(locked.until());
            }
            case WrongPassword wrong -> throw identifierFailure(identifier.key(), now);
            case Unknown unknown -> {
                passwordEncoder.matches(request.password(), dummyHash); //same cost as a real check
                throw identifierFailure(identifier.key(), now);
            }
        };
    }

    private Outcome attempt(AccountShard shard, Target target, String password) {
        Optional<LoginAccount> found = target.userId() != null
                ? logins.lockByUserId(shard, target.userId())
                : logins.lockByEmail(shard, target.email());
        if (found.isEmpty()) {
            return new Unknown();
        }
        LoginAccount account = found.get();
        if (account.isLocked()) {
            return new Locked(account.activeLockUntil().toInstant()); //not counted: the lock is not extended
        }

        boolean passwordOk = account.hasLocalPassword() && passwordEncoder.matches(password, account.passwordHash());
        if (!passwordOk) {
            if (!account.hasLocalPassword()) {
                passwordEncoder.matches(password, dummyHash);
            }
            int failures = logins.recordFailure(shard, account.userId(), lockout.window());
            if (failures >= lockout.maxFailures()) {
                return new NewlyLocked(logins.lockAccount(shard, account.userId(), lockout.duration()).toInstant());
            }
            return new WrongPassword();
        }

        logins.clearFailures(shard, account.userId());
        if (!account.isActive()) {
            return new NotActivated(); //only after the password was correct
        }

        UUID sessionId = UUID.randomUUID();
        RefreshTokens.Issued refresh = RefreshTokens.issue(shard.shardId(), sessionId);
        Instant refreshExpiresAt = logins.insertSession(shard, sessionId, account.userId(), refresh.hash(), refreshTtl)
                .toInstant();
        AccessTokens.Issued access = accessTokens.issue(account.userId(), account.role(), sessionId);
        return new Success(LoginResponse.bearer(
                new LoginResponse.Customer(account.userId(), account.role(), account.email()),
                access.token(), access.expiresAt(), refresh.value(), refreshExpiresAt));
    }

    private ApiException identifierFailure(String key, Instant now) {
        long failures = attempts.recordFailure(key, now, lockout.window());
        if (failures >= lockout.maxFailures()) {
            Instant until = now.plus(lockout.duration());
            attempts.lock(key, now, until);
            return ApiException.locked(until);
        }
        return ApiException.of(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials");
    }

    private Optional<Target> resolve(Identifier identifier) {
        if (identifier.email() != null) {
            Optional<Short> cached = routingCache.findEmailRoute(identifier.email());
            if (cached.isPresent()) {
                return Optional.of(new Target(cached.get(), null, identifier.email()));
            }
            return emailRoute(identifier.email());
        }
        if (identifier.phoneE164() != null) {
            return directory.findRouteByPhone(identifier.phoneE164())
                    .flatMap(found -> usableTarget(found, null));
        }
        return Optional.empty();
    }

    //A MIGRATING route left by a move that stopped is finished or undone first (M2-22 review P2)
    private Optional<Target> emailRoute(String email) {
        return directory.findRouteByEmail(email).flatMap(found -> usableTarget(found, email));
    }

    //MOVING while a move for this account is still running (review round 2). cacheEmail is null for phone login.
    private Optional<Target> usableTarget(DirectoryRoute found, String cacheEmail) {
        Optional<DirectoryRoute> usable = recovery.settleMigration(found);
        if (usable.isEmpty()) {
            return found.isMigrating() ? Optional.of(MOVING) : Optional.empty();
        }
        DirectoryRoute route = usable.get();
        if (cacheEmail != null) {
            routingCache.putEmailRoute(cacheEmail, route.shardId());
        }
        return Optional.of(new Target(route.shardId(), route.userId(), null));
    }

    //The account is between shards. Same reply and the same cost as an unknown identifier, but never counted,
    //so a move cannot push the customer into the lockout (M2-22 review round 2).
    private ApiException movingAccount(String password) {
        passwordEncoder.matches(password, dummyHash);
        return ApiException.of(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Invalid credentials");
    }

    record Identifier(String key, String email, String phoneE164) {
        static Identifier of(String raw) {
            String trimmed = raw.trim();
            if (trimmed.contains("@")) {
                String email = IdentityFormats.normalizeEmail(trimmed);
                return new Identifier(email, email, null);
            }
            return IdentityFormats.parsePhone(trimmed)
                    .map(phone -> new Identifier(phone.e164(), null, phone.e164()))
                    .orElseGet(() -> new Identifier(trimmed.toLowerCase(Locale.ROOT), null, null));
        }
    }
    private record Target(short shardId, UUID userId, String email, boolean moving) {
        Target(short shardId, UUID userId, String email) {
            this(shardId, userId, email, false);
        }
    }
    
    private static final Target MOVING = new Target((short) 0, null, null, true);
    private sealed interface Outcome permits Success, NotActivated, Locked, NewlyLocked, WrongPassword, Unknown {}
    private record Success(LoginResponse response) implements Outcome {}
    private record NotActivated() implements Outcome {}
    private record Locked(Instant until) implements Outcome {}
    private record NewlyLocked(Instant until) implements Outcome {}
    private record WrongPassword() implements Outcome {}
    private record Unknown() implements Outcome {}
}
