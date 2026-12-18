package vn.rmit.roomscanner.cp.identity.service;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.identity.config.SessionSettings;
import vn.rmit.roomscanner.cp.identity.domain.StoredSession;
import vn.rmit.roomscanner.cp.identity.dto.LoginResponse;
import vn.rmit.roomscanner.cp.identity.error.ApiException;
import vn.rmit.roomscanner.cp.identity.repository.AccountDirectoryRepository;
import vn.rmit.roomscanner.cp.identity.repository.AccountShard;
import vn.rmit.roomscanner.cp.identity.repository.AccountShardRegistry;
import vn.rmit.roomscanner.cp.identity.repository.LoginRepository;
import vn.rmit.roomscanner.cp.identity.repository.RevocationRepository;
import vn.rmit.roomscanner.cp.identity.repository.RoutingCacheRepository;

@Service
public class SessionService {
    private static final Logger log = LoggerFactory.getLogger(SessionService.class);

    private final AccountShardRegistry shards;
    private final AccountDirectoryRepository directory;
    private final LoginRepository logins;
    private final AccessTokens accessTokens;
    private final RevocationRepository revocation;
    private final RoutingCacheRepository routingCache;
    private final Duration accessTtl;
    private final Duration refreshTtl;

    public SessionService(AccountShardRegistry shards, AccountDirectoryRepository directory, LoginRepository logins,
            AccessTokens accessTokens, RevocationRepository revocation, RoutingCacheRepository routingCache,
            SessionSettings settings) {
        this.shards = shards;
        this.directory = directory;
        this.logins = logins;
        this.accessTokens = accessTokens;
        this.revocation = revocation;
        this.routingCache = routingCache;
        this.accessTtl = settings.session().accessTtl();
        this.refreshTtl = settings.session().refreshTtl();
    }

    public LoginResponse refresh(String refreshToken) {
        RefreshTokens.Parsed presented = RefreshTokens.parse(refreshToken).orElseThrow(SessionService::invalidRefresh);
        AccountShard shard = shard(presented.shardId()).orElseThrow(SessionService::invalidRefresh);
        RefreshOutcome outcome = shard.transaction().execute(status -> rotate(shard, presented));
        if (outcome instanceof Invalid) {
            // The account moved shard after this token was issued (CP-PROFILE-U02)
            Optional<AccountShard> moved = movedShard(presented);
            if (moved.isPresent()) {
                AccountShard current = moved.get();
                outcome = current.transaction().execute(status -> rotate(current, presented));
            }
        }
        return switch (outcome) {
            case Rotated rotated -> rotated.response();
            case Reused reused -> {
                revokeAccess(presented.sessionId());
                throw invalidRefresh();
            }
            case Invalid invalid -> throw invalidRefresh();
        };
    }

    private RefreshOutcome rotate(AccountShard shard, RefreshTokens.Parsed presented) {
        Optional<StoredSession> found = logins.lockSession(shard, presented.sessionId());
        if (found.isEmpty() || !found.get().isUsable()) {
            return new Invalid();
        }
        StoredSession session = found.get();
        if (!RefreshTokens.matches(session.refreshTokenHash(), presented.hash())) {
            logins.revokeSession(shard, session.sessionId()); //committed before the 401
            return new Reused();
        }
        RefreshTokens.Issued next = RefreshTokens.issue(shard.shardId(), session.sessionId());
        Instant refreshExpiresAt = logins.rotateSession(shard, session.sessionId(), next.hash(), refreshTtl).toInstant();
        AccessTokens.Issued access = accessTokens.issue(session.userId(), session.role(), session.sessionId(),
                session.googleSubject());
        return new Rotated(LoginResponse.bearer(
                new LoginResponse.Customer(session.userId(), session.role(), session.email()),
                access.token(), access.expiresAt(), next.value(), refreshExpiresAt));
    }

    public void logout(String refreshToken, String authorizationHeader) {
        Map<UUID, Short> sessions = new LinkedHashMap<>(); //session id -> shard id
        RefreshTokens.parse(refreshToken)
                .ifPresent(presented -> owningShard(presented)
                        .ifPresent(shardId -> sessions.put(presented.sessionId(), shardId)));
        accessTokens.read(AccessTokenGuard.bearerToken(authorizationHeader))
                .ifPresent(claims -> directory.findRoute(claims.userId())
                        .ifPresent(route -> sessions.putIfAbsent(claims.sessionId(), route.shardId())));
        if (sessions.isEmpty()) {
            throw AccessTokenGuard.unauthenticated();
        }
        sessions.forEach((sessionId, shardId) -> {
            logins.revokeSession(shards.get(shardId), sessionId);
            revokeAccess(sessionId);
        });
    }

    private Optional<Short> owningShard(RefreshTokens.Parsed presented) {
        if (ownsSession(presented, presented.shardId())) {
            return Optional.of(presented.shardId());
        }
        return movedShard(presented)
                .map(AccountShard::shardId)
                .filter(shardId -> ownsSession(presented, shardId));
    }

    private Optional<AccountShard> movedShard(RefreshTokens.Parsed presented) {
        return routingCache.findMovedSession(presented.sessionId())
                .filter(shardId -> shardId != presented.shardId())
                .flatMap(this::shard);
    }

    private boolean ownsSession(RefreshTokens.Parsed presented, short shardId) {
        return shard(shardId)
                .flatMap(shard -> logins.lockSession(shard, presented.sessionId()))
                .filter(session -> RefreshTokens.matches(session.refreshTokenHash(), presented.hash()))
                .isPresent();
    }

    private void revokeAccess(UUID sessionId) {
        try {
            revocation.revoke(sessionId, accessTtl);
        } catch (RuntimeException e) {
            log.warn("Revocation Redis unavailable, session {} not blocked: {}", sessionId, e.getClass().getSimpleName());
            throw ApiException.unavailable("Sign-out could not be completed. Try again.");
        }
    }

    private Optional<AccountShard> shard(short shardId) {
        try {
            return Optional.of(shards.get(shardId));
        } catch (IllegalStateException e) {
            return Optional.empty(); //a shard id we never issued
        }
    }

    private static ApiException invalidRefresh() {
        return ApiException.of(HttpStatus.UNAUTHORIZED, "REFRESH_TOKEN_INVALID", "Sign in again.");
    }

    private sealed interface RefreshOutcome permits Rotated, Reused, Invalid {}
    private record Rotated(LoginResponse response) implements RefreshOutcome {}
    private record Reused() implements RefreshOutcome {}
    private record Invalid() implements RefreshOutcome {}
}
