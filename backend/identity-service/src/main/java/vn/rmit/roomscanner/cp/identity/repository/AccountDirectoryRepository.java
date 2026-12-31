package vn.rmit.roomscanner.cp.identity.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.identity.domain.DuplicateIdentifierException;
import vn.rmit.roomscanner.cp.identity.dto.CountryOption;
import java.time.Duration;
import vn.rmit.roomscanner.cp.identity.domain.DirectoryRoute;
import vn.rmit.roomscanner.cp.identity.domain.MigrationState;

@Repository
public class AccountDirectoryRepository {
    private final JdbcClient jdbc;

    public AccountDirectoryRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public List<CountryOption> listCountries() {
        return jdbc.sql("SELECT country_code AS code, country_name AS name, dialing_code FROM country ORDER BY name")
                .query(CountryOption.class)
                .list();
    }

    public Optional<Short> findShardForCountry(String countryCode) {
        return jdbc.sql("SELECT account_shard_id FROM country WHERE country_code = :code")
                .param("code", countryCode)
                .query(Short.class)
                .optional();
    }

    //Reserves the email and phone before the shard write. The unique constraints make this the duplicate
    public void reservePending(UUID userId, String emailNormalized, String phoneE164, short shardId) {
        try {
            jdbc.sql("""
                    INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id, routing_state)
                    VALUES (:userId, :email, :phone, :shardId, 'PENDING')
                    """)
                    .param("userId", userId)
                    .param("email", emailNormalized)
                    .param("phone", phoneE164)
                    .param("shardId", shardId)
                    .update();
        } catch (DuplicateKeyException e) {
            String detail = String.valueOf(e.getMostSpecificCause().getMessage());
            throw new DuplicateIdentifierException(detail.contains("uk_account_directory_phone") ? "phone" : "email");
        }
    }

    //Google registration: also reserves the Google subject, so one Google account can own only one route
    public void reservePendingGoogle(UUID userId, String emailNormalized, String phoneE164, short shardId,
            String googleSubject) {
        try {
            jdbc.sql("""
                    INSERT INTO account_directory (user_id, email_normalized, phone_e164, shard_id,
                                                   sso_provider, sso_subject, routing_state)
                    VALUES (:userId, :email, :phone, :shardId, 'GOOGLE', :subject, 'PENDING')
                    """)
                    .param("userId", userId)
                    .param("email", emailNormalized)
                    .param("phone", phoneE164)
                    .param("shardId", shardId)
                    .param("subject", googleSubject)
                    .update();
        } catch (DuplicateKeyException e) {
            String detail = String.valueOf(e.getMostSpecificCause().getMessage());
            if (detail.contains("uk_account_directory_phone")) {
                throw new DuplicateIdentifierException("phone");
            }
            throw new DuplicateIdentifierException(detail.contains("uk_account_directory_sso") ? "google" : "email");
        }
    }

    public Optional<DirectoryRoute> findRouteByGoogleSubject(String googleSubject) {
        return jdbc.sql("""
                SELECT user_id, shard_id, routing_state FROM account_directory
                WHERE sso_provider = 'GOOGLE' AND sso_subject = :subject
                """)
                .param("subject", googleSubject)
                .query(DirectoryRoute.class)
                .optional();
    }

    //The account is on its shard: login may now use this route. False if the route was not PENDING.
    public boolean markActive(UUID userId) {
        return jdbc.sql("""
                UPDATE account_directory SET routing_state = 'ACTIVE', updated_at = now()
                WHERE user_id = :userId AND routing_state = 'PENDING'
                """)
                .param("userId", userId)
                .update() == 1;
    }

    //The shard write failed: free the email and phone again
    public void deletePending(UUID userId) {
        jdbc.sql("DELETE FROM account_directory WHERE user_id = :userId AND routing_state = 'PENDING'")
                .param("userId", userId)
                .update();
    }
    
    public boolean updatePhone(UUID userId, String expectedPhone, String phoneE164) {
        try {
            return jdbc.sql("""
                    UPDATE account_directory SET phone_e164 = :phone, updated_at = now()
                    WHERE user_id = :userId AND routing_state = 'ACTIVE' AND phone_e164 = :expectedPhone
                    """)
                    .param("expectedPhone", expectedPhone)
                    .param("phone", phoneE164)
                    .param("userId", userId)
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            throw new DuplicateIdentifierException("phone");
        }
    }

    //CP-PROFILE-U02 step 1: freezes the route while the account moves. Login skips a MIGRATING route.
    //The new phone is reserved here too, so the unique constraint still decides duplicates.
    //The target and the old phone are recorded so RouteRecovery can finish or undo a move that stopped.
    public boolean beginMigration(UUID userId, short fromShardId, short toShardId, String phoneE164,
            String oldPhoneE164) {
        try {
            return jdbc.sql("""
                    UPDATE account_directory
                    SET routing_state = 'MIGRATING', phone_e164 = :phone, updated_at = now(),
                        migration_target_shard = :to, migration_old_phone = :oldPhone, migration_started_at = now()
                    WHERE user_id = :userId AND shard_id = :from AND routing_state = 'ACTIVE'
                    """)
                    .param("phone", phoneE164)
                    .param("to", toShardId)
                    .param("oldPhone", oldPhoneE164)
                    .param("userId", userId)
                    .param("from", fromShardId)
                    .update() == 1;
        } catch (DuplicateKeyException e) {
            throw new DuplicateIdentifierException("phone");
        }
    }

    //Step 2: the copy is on the target shard. From here profile, login and refresh use the target shard.
    public boolean finishMigration(UUID userId, short toShardId) {
        return jdbc.sql("""
                UPDATE account_directory
                SET shard_id = :to, routing_state = 'ACTIVE', updated_at = now(),
                    migration_target_shard = NULL, migration_old_phone = NULL, migration_started_at = NULL
                WHERE user_id = :userId AND routing_state = 'MIGRATING'
                """)
                .param("to", toShardId)
                .param("userId", userId)
                .update() == 1;
    }

    //The move did not switch: the account stays where it was, with its old phone
    public void abortMigration(UUID userId, String oldPhoneE164) {
        jdbc.sql("""
                UPDATE account_directory
                SET routing_state = 'ACTIVE', phone_e164 = :phone, updated_at = now(),
                    migration_target_shard = NULL, migration_old_phone = NULL, migration_started_at = NULL
                WHERE user_id = :userId AND routing_state = 'MIGRATING'
                """)
                .param("phone", oldPhoneE164)
                .param("userId", userId)
                .update();
    }

    //True while the route still belongs to this move. recover checks it again once it holds the source lock.
    public boolean isMigratingTo(UUID userId, short toShardId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM account_directory
                    WHERE user_id = :userId AND routing_state = 'MIGRATING' AND migration_target_shard = :to)
                """)
                .param("userId", userId)
                .param("to", toShardId)
                .query(Boolean.class)
                .single();
    }

    //A move for this account that started longer than {@code timeout} ago, measured with the database clock
    public Optional<MigrationState> findStaleMigration(UUID userId, Duration timeout) {
        return jdbc.sql(STALE_MIGRATIONS + " AND user_id = :userId")
                .param("seconds", timeout.toSeconds())
                .param("userId", userId)
                .query(MigrationState.class)
                .optional();
    }

    //Every move that stopped, for the scheduled sweep
    public List<MigrationState> findStaleMigrations(Duration timeout) {
        return jdbc.sql(STALE_MIGRATIONS + " ORDER BY migration_started_at LIMIT 50")
                .param("seconds", timeout.toSeconds())
                .query(MigrationState.class)
                .list();
    }

    private static final String STALE_MIGRATIONS = """
            SELECT user_id, shard_id AS source_shard_id, migration_target_shard AS target_shard_id,
                   migration_old_phone AS old_phone_e164
            FROM account_directory
            WHERE routing_state = 'MIGRATING' AND migration_target_shard IS NOT NULL
              AND migration_started_at < now() - (:seconds * interval '1 second')
            """;

    public Optional<DirectoryRoute> findRoute(UUID userId) {
        return jdbc.sql("SELECT user_id, shard_id, routing_state FROM account_directory WHERE user_id = :userId")
                .param("userId", userId)
                .query(DirectoryRoute.class)
                .optional();
    }

    public Optional<DirectoryRoute> findRouteByEmail(String emailNormalized) {
        return jdbc.sql("""
                SELECT user_id, shard_id, routing_state FROM account_directory WHERE email_normalized = :email
                """)
                .param("email", emailNormalized)
                .query(DirectoryRoute.class)
                .optional();
    }

    public Optional<DirectoryRoute> findRouteByPhone(String phoneE164) {
        return jdbc.sql("""
                SELECT user_id, shard_id, routing_state FROM account_directory WHERE phone_e164 = :phone
                """)
                .param("phone", phoneE164)
                .query(DirectoryRoute.class)
                .optional();
    }

    //PENDING routes that hold this email or this phone (at most two rows)
    public List<DirectoryRoute> findPendingRoutes(String emailNormalized, String phoneE164) {
        return jdbc.sql("""
                SELECT user_id, shard_id, routing_state FROM account_directory
                WHERE routing_state = 'PENDING' AND (email_normalized = :email OR phone_e164 = :phone)
                """)
                .param("email", emailNormalized)
                .param("phone", phoneE164)
                .query(DirectoryRoute.class)
                .list();
    }

    //True if the route is still PENDING and older than {@code timeout}, measured with the database clock
    public boolean isStalePending(UUID userId, Duration timeout) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM account_directory
                    WHERE user_id = :userId AND routing_state = 'PENDING'
                      AND created_at < now() - (:seconds * interval '1 second'))
                """)
                .param("userId", userId)
                .param("seconds", timeout.toSeconds())
                .query(Boolean.class)
                .single();
    }

    //Deletes a stale PENDING route. Only RouteRecovery calls it, after it holds the shard claim for this user id.
    public boolean deleteAbandonedPending(UUID userId, Duration timeout) {
        return jdbc.sql("""
                DELETE FROM account_directory
                WHERE user_id = :userId AND routing_state = 'PENDING'
                  AND created_at < now() - (:seconds * interval '1 second')
                """)
                .param("userId", userId)
                .param("seconds", timeout.toSeconds())
                .update() == 1;
    }
}
