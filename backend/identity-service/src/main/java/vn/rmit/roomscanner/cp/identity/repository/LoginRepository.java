package vn.rmit.roomscanner.cp.identity.repository;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.identity.domain.LoginAccount;
import vn.rmit.roomscanner.cp.identity.domain.StoredSession;

@Repository
public class LoginRepository {
    private static final String ACCOUNT_COLUMNS = """
            SELECT user_id, role, email, password_hash, status,
                   CASE WHEN locked_until > now() THEN locked_until END AS active_lock_until,
                   auth_provider, sso_subject
            FROM user_account
            """;

    public Optional<LoginAccount> lockByEmail(AccountShard shard, String emailNormalized) {
        return shard.jdbc().sql(ACCOUNT_COLUMNS + " WHERE lower(email) = :email FOR UPDATE")
                .param("email", emailNormalized)
                .query(LoginAccount.class)
                .optional();
    }

    public Optional<LoginAccount> lockByUserId(AccountShard shard, UUID userId) {
        return shard.jdbc().sql(ACCOUNT_COLUMNS + " WHERE user_id = :userId FOR UPDATE")
                .param("userId", userId)
                .query(LoginAccount.class)
                .optional();
    }

    public int recordFailure(AccountShard shard, UUID userId, Duration window) {
        shard.jdbc().sql("INSERT INTO login_failure (user_id) VALUES (:userId)")
                .param("userId", userId)
                .update();
        return shard.jdbc().sql("""
                SELECT count(*) FROM login_failure
                WHERE user_id = :userId AND failed_at > now() - (:seconds * interval '1 second')
                """)
                .param("userId", userId)
                .param("seconds", window.toSeconds())
                .query(Integer.class)
                .single();
    }

    public void clearFailures(AccountShard shard, UUID userId) {
        shard.jdbc().sql("DELETE FROM login_failure WHERE user_id = :userId")
                .param("userId", userId)
                .update();
    }

    public OffsetDateTime lockAccount(AccountShard shard, UUID userId, Duration duration) {
        clearFailures(shard, userId);
        return shard.jdbc().sql("""
                UPDATE user_account
                SET locked_until = now() + (:seconds * interval '1 second'), updated_at = now(), version = version + 1
                WHERE user_id = :userId
                RETURNING locked_until
                """)
                .param("userId", userId)
                .param("seconds", duration.toSeconds())
                .query(OffsetDateTime.class)
                .single();
    }

    public OffsetDateTime insertSession(AccountShard shard, UUID sessionId, UUID userId, byte[] refreshHash,
            Duration refreshTtl) {
        return shard.jdbc().sql("""
                INSERT INTO auth_session (session_id, user_id, refresh_token_hash, refresh_expires_at)
                VALUES (:sessionId, :userId, :hash, now() + (:seconds * interval '1 second'))
                RETURNING refresh_expires_at
                """)
                .param("sessionId", sessionId)
                .param("userId", userId)
                .param("hash", refreshHash)
                .param("seconds", refreshTtl.toSeconds())
                .query(OffsetDateTime.class)
                .single();
    }

    public Optional<StoredSession> lockSession(AccountShard shard, UUID sessionId) {
        return shard.jdbc().sql("""
                SELECT s.session_id, s.user_id, u.role, u.email, u.status, s.refresh_token_hash,
                       s.refresh_expires_at, s.revoked_at, (s.refresh_expires_at > now()) AS unexpired,
                       u.auth_provider, u.sso_subject
                FROM auth_session s
                JOIN user_account u ON u.user_id = s.user_id
                WHERE s.session_id = :sessionId
                FOR UPDATE OF s
                """)
                .param("sessionId", sessionId)
                .query(StoredSession.class)
                .optional();
    }

    public OffsetDateTime rotateSession(AccountShard shard, UUID sessionId, byte[] newRefreshHash,
            Duration refreshTtl) {
        return shard.jdbc().sql("""
                UPDATE auth_session
                SET refresh_token_hash = :hash, refresh_expires_at = now() + (:seconds * interval '1 second'),
                    rotated_at = now()
                WHERE session_id = :sessionId
                RETURNING refresh_expires_at
                """)
                .param("sessionId", sessionId)
                .param("hash", newRefreshHash)
                .param("seconds", refreshTtl.toSeconds())
                .query(OffsetDateTime.class)
                .single();
    }

    public boolean revokeSession(AccountShard shard, UUID sessionId) {
        return shard.jdbc().sql("UPDATE auth_session SET revoked_at = now() WHERE session_id = :sessionId AND revoked_at IS NULL")
                .param("sessionId", sessionId)
                .update() == 1;
    }
}
