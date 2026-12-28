package vn.rmit.roomscanner.cp.identity.repository;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.List;

import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.identity.domain.NewUserAccount;
import vn.rmit.roomscanner.cp.identity.domain.StoredToken;
import java.time.Duration;
import vn.rmit.roomscanner.cp.identity.domain.AccountForActivation;
import vn.rmit.roomscanner.cp.identity.domain.CustomerProfile;
import vn.rmit.roomscanner.cp.identity.domain.NewGoogleAccount;
import vn.rmit.roomscanner.cp.identity.domain.ProfileChanges;
import vn.rmit.roomscanner.cp.identity.domain.ActivatedCustomer;

@Repository
public class UserAccountRepository {
    public void insertPendingAccount(AccountShard shard, NewUserAccount account) {
        shard.jdbc().sql("""
                INSERT INTO user_account (user_id, email, phone_dial_code, phone_number, country_of_residence,
                                          birthday, password_hash, passport_ciphertext, auth_provider, status)
                VALUES (:userId, :email, :dialCode, :number, :country,
                        :birthday, :passwordHash, :passport, 'LOCAL', 'PENDING_ACTIVATION')
                """)
                .param("userId", account.userId())
                .param("email", account.email())
                .param("dialCode", account.phoneDialCode())
                .param("number", account.phoneNumber())
                .param("country", account.countryOfResidence())
                .param("birthday", account.birthday())
                .param("passwordHash", account.passwordHash())
                .param("passport", account.passportCiphertext())
                .update();
    }

    //Google SSO account (HTTP-04): no password_hash, so the shard's CHECK keeps it out of password login
    public void insertGoogleAccount(AccountShard shard, NewGoogleAccount account, Instant activatedAt) {
        shard.jdbc().sql("""
                INSERT INTO user_account (user_id, email, phone_dial_code, phone_number, country_of_residence,
                                          birthday, display_name, passport_ciphertext, auth_provider, sso_subject,
                                          status, activated_at)
                VALUES (:userId, :email, :dialCode, :number, :country,
                        :birthday, :displayName, :passport, 'GOOGLE', :subject, 'ACTIVE', :activatedAt)
                """)
                .param("userId", account.userId())
                .param("email", account.email())
                .param("dialCode", account.phoneDialCode())
                .param("number", account.phoneNumber())
                .param("country", account.countryOfResidence())
                .param("birthday", account.birthday())
                .param("displayName", account.displayName())
                .param("subject", account.googleSubject())
                .param("passport", account.passportCiphertext())
                .param("activatedAt", utc(activatedAt))
                .update();
    }
    
    public void insertActivationToken(AccountShard shard, UUID tokenId, UUID userId, byte[] tokenHash,
            Instant expiresAt) {
        shard.jdbc().sql("""
                INSERT INTO account_token (token_id, user_id, purpose, token_hash, expires_at)
                VALUES (:tokenId, :userId, 'ACTIVATION', :hash, :expiresAt)
                """)
                .param("tokenId", tokenId)
                .param("userId", userId)
                .param("hash", tokenHash)
                .param("expiresAt", utc(expiresAt))
                .update();
    }

    //Locks the token row so two clicks on the same link cannot both activate
    public Optional<StoredToken> lockActivationToken(AccountShard shard, UUID userId, byte[] tokenHash) {
        return shard.jdbc().sql("""
                SELECT token_id, expires_at, used_at FROM account_token
                WHERE token_hash = :hash AND user_id = :userId AND purpose = 'ACTIVATION'
                FOR UPDATE
                """)
                .param("hash", tokenHash)
                .param("userId", userId)
                .query(StoredToken.class)
                .optional();
    }

    public void markTokenUsed(AccountShard shard, UUID tokenId, Instant usedAt) {
        shard.jdbc().sql("UPDATE account_token SET used_at = :usedAt WHERE token_id = :tokenId")
                .param("usedAt", utc(usedAt))
                .param("tokenId", tokenId)
                .update();
    }

    //Returns false if the account was not pending
    public boolean activate(AccountShard shard, UUID userId, Instant activatedAt) {
        int updated = shard.jdbc().sql("""
                UPDATE user_account
                SET status = 'ACTIVE', activated_at = :at, updated_at = :at, version = version + 1
                WHERE user_id = :userId AND status = 'PENDING_ACTIVATION'
                """)
                .param("at", utc(activatedAt))
                .param("userId", userId)
                .update();
        return updated == 1;
    }

    //Active customers Membership has not been told about, oldest first (M2-35).
    public List<ActivatedCustomer> findUnannounced(AccountShard shard, int limit) {
        return shard.jdbc().sql("""
                SELECT user_id, COALESCE(activated_at, created_at) AS activated_at FROM user_account
                WHERE status = 'ACTIVE' AND role = 'CUSTOMER' AND activation_announced_at IS NULL
                ORDER BY created_at LIMIT :limit
                """)
                .param("limit", limit)
                .query(ActivatedCustomer.class)
                .list();
    }

    public void markAnnounced(AccountShard shard, List<UUID> userIds) {
        shard.jdbc().sql("UPDATE user_account SET activation_announced_at = now() WHERE user_id IN (:userIds)")
                .param("userIds", userIds)
                .update();
    }

    public boolean exists(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("SELECT EXISTS (SELECT 1 FROM user_account WHERE user_id = :userId)")
                .param("userId", userId)
                .query(Boolean.class)
                .single();
    }

        //True if the caller now owns this user id on the shard. Waits while another open transaction holds it.
    public boolean claimUserId(AccountShard shard, UUID userId, String claimedBy) {
        return shard.jdbc().sql("""
                INSERT INTO registration_claim (user_id, claimed_by) VALUES (:userId, :by)
                ON CONFLICT (user_id) DO NOTHING
                """)
                .param("userId", userId)
                .param("by", claimedBy)
                .update() == 1;
    }

    //Who holds the claim for this user id on the shard: REGISTRATION, CLEANUP, or empty
    public Optional<String> findClaimOwner(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("SELECT claimed_by FROM registration_claim WHERE user_id = :userId")
                .param("userId", userId)
                .query(String.class)
                .optional();
    }

    //Removes an account and its tokens (ON DELETE CASCADE)
    public void deleteAccount(AccountShard shard, UUID userId) {
        shard.jdbc().sql("DELETE FROM user_account WHERE user_id = :userId")
                .param("userId", userId)
                .update();
    }

    public Optional<AccountForActivation> findAccount(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("SELECT email, status FROM user_account WHERE user_id = :userId")
                .param("userId", userId)
                .query(AccountForActivation.class)
                .optional();
    }

    //Locks the account row: concurrent resends for one account run one after another
    public Optional<AccountForActivation> lockAccount(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("SELECT email, status FROM user_account WHERE user_id = :userId FOR UPDATE")
                .param("userId", userId)
                .query(AccountForActivation.class)
                .optional();
    }

    //True if an activation token was issued within {@code interval}, measured with the database clock.
    public boolean hasRecentActivationToken(AccountShard shard, UUID userId, Duration interval) {
        return shard.jdbc().sql("""
                SELECT EXISTS (
                    SELECT 1 FROM account_token
                    WHERE user_id = :userId AND purpose = 'ACTIVATION'
                      AND created_at > now() - (:seconds * interval '1 second'))
                """)
                .param("userId", userId)
                .param("seconds", interval.toSeconds())
                .query(Boolean.class)
                .single();
    }

    //After a replacement link is sent, older unused links stop working (ACTIVATION_TOKEN_INVALID)
    public void deleteOtherUnusedActivationTokens(AccountShard shard, UUID userId, UUID keepTokenId) {
        shard.jdbc().sql("""
                DELETE FROM account_token
                WHERE user_id = :userId AND purpose = 'ACTIVATION' AND used_at IS NULL AND token_id <> :keep
                """)
                .param("userId", userId)
                .param("keep", keepTokenId)
                .update();
    }

    //Removes a replacement link that was never delivered, so the previous link keeps working
    public void deleteActivationToken(AccountShard shard, UUID tokenId) {
        shard.jdbc().sql("DELETE FROM account_token WHERE token_id = :tokenId AND used_at IS NULL")
                .param("tokenId", tokenId)
                .update();
    }

    public Optional<CustomerProfile> findProfile(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("""
                SELECT user_id, email, phone_dial_code, phone_number, country_of_residence, birthday,
                       display_name, avatar_url, auth_provider
                FROM user_account
                WHERE user_id = :userId AND status = 'ACTIVE'
                """)
                .param("userId", userId)
                .query(CustomerProfile.class)
                .optional();
    }
    
    public boolean updateProfile(AccountShard shard, UUID userId, String previousCountry, ProfileChanges changes) {
        String passportSet = changes.keepPassport() ? "" : ", passport_ciphertext = :passport";
        var statement = shard.jdbc().sql("""
                UPDATE user_account
                SET phone_dial_code = :dialCode, phone_number = :number, country_of_residence = :country,
                    birthday = :birthday, display_name = :displayName%s, updated_at = now(), version = version + 1
                WHERE user_id = :userId AND status = 'ACTIVE'
                  AND country_of_residence = :previousCountry
                """.formatted(passportSet))
                .param("previousCountry", previousCountry)
                .param("dialCode", changes.phoneDialCode())
                .param("number", changes.phoneNumber())
                .param("country", changes.countryOfResidence())
                .param("birthday", changes.birthday())
                .param("displayName", changes.displayName(), java.sql.Types.VARCHAR)
                .param("userId", userId);
        if (!changes.keepPassport()) {
            statement = statement.param("passport", changes.passportCiphertext(), java.sql.Types.BINARY);
        }
        return statement.update() == 1;
    }

    public boolean updateAvatar(AccountShard shard, UUID userId, String avatarUrl) {
        return shard.jdbc().sql("""
                UPDATE user_account SET avatar_url = :url, updated_at = now(), version = version + 1
                WHERE user_id = :userId AND status = 'ACTIVE'
                """)
                .param("url", avatarUrl)
                .param("userId", userId)
                .update() == 1;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
