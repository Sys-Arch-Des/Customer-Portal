package vn.rmit.roomscanner.cp.identity.repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.identity.domain.DuplicateIdentifierException;
import vn.rmit.roomscanner.cp.identity.dto.CountryOption;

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

    //The account is on its shard: login may now use this route
    public void markActive(UUID userId) {
        jdbc.sql("""
                UPDATE account_directory SET routing_state = 'ACTIVE', updated_at = now()
                WHERE user_id = :userId AND routing_state = 'PENDING'
                """)
                .param("userId", userId)
                .update();
    }

    //The shard write failed: free the email and phone again
    public void deletePending(UUID userId) {
        jdbc.sql("DELETE FROM account_directory WHERE user_id = :userId AND routing_state = 'PENDING'")
                .param("userId", userId)
                .update();
    }

    public Optional<Short> findActiveShardForUser(UUID userId) {
        return jdbc.sql("SELECT shard_id FROM account_directory WHERE user_id = :userId AND routing_state = 'ACTIVE'")
                .param("userId", userId)
                .query(Short.class)
                .optional();
    }
}
