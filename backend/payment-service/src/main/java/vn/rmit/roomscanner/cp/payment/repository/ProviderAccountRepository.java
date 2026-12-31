package vn.rmit.roomscanner.cp.payment.repository;

import java.util.Optional;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * {@code provider_account}: provider PSP accounts registered by Team 13's operator hand-over (contract §8.8),
 * keyed by {@code (platform_code, pp_provider_id, gateway, purpose)}. Holds only a secret reference and a masked
 * reference, never a secret.
 */
@Repository
public class ProviderAccountRepository {

    public enum Purpose { RETURN_SOURCE, RELEASE_PAYEE }

    public enum Status { ACTIVE, DISABLED }

    public record Key(String platformCode, String providerId, String gateway, Purpose purpose) {
        @Override
        public String toString() {
            return platformCode + "/" + providerId + "/" + gateway + "/" + purpose;
        }
    }

    public record Account(Key key, Status status, String receiver, String receiverType, String secretRef,
                          String maskedReference) {
        @Override
        public String toString() {
            // The receiver may be an email address: only the masked reference is ever printed.
            return "Account[" + key + ", " + status + ", ****" + (maskedReference == null ? "" : maskedReference) + "]";
        }
    }

    private final JdbcClient db;

    public ProviderAccountRepository(JdbcClient db) {
        this.db = db;
    }

    /** Inserts or replaces the account (idempotent: the same file gives the same rows). */
    public void upsert(Account account) {
        db.sql("""
                        INSERT INTO provider_account (platform_code, pp_provider_id, gateway, purpose, status, receiver,
                            receiver_type, secret_ref, masked_reference)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (platform_code, pp_provider_id, gateway, purpose) DO UPDATE
                        SET status = excluded.status, receiver = excluded.receiver,
                            receiver_type = excluded.receiver_type, secret_ref = excluded.secret_ref,
                            masked_reference = excluded.masked_reference,
                            updated_at = CASE WHEN (provider_account.status, provider_account.receiver,
                                    provider_account.receiver_type, provider_account.secret_ref,
                                    provider_account.masked_reference)
                                IS NOT DISTINCT FROM (excluded.status, excluded.receiver, excluded.receiver_type,
                                    excluded.secret_ref, excluded.masked_reference)
                                THEN provider_account.updated_at ELSE now() END""")
                .params(account.key().platformCode(), account.key().providerId(), account.key().gateway(),
                        account.key().purpose().name(), account.status().name(), account.receiver(),
                        account.receiverType(), account.secretRef(), account.maskedReference())
                .update();
    }

    /** Disables a registered account and keeps its references; returns false when the key is unknown. */
    public boolean disable(Key key) {
        return db.sql("""
                        UPDATE provider_account SET status = 'DISABLED', updated_at = now()
                        WHERE platform_code = ? AND pp_provider_id = ? AND gateway = ? AND purpose = ?
                          AND status <> 'DISABLED'""")
                .params(key.platformCode(), key.providerId(), key.gateway(), key.purpose().name()).update() == 1
                || find(key).isPresent();
    }

    /** Whether the key has an {@code ACTIVE} row (M2-41: escrow needs an ACTIVE RELEASE_PAYEE, ESCROW.md rule 6). */
    public boolean active(Key key) {
        return find(key).filter(account -> account.status() == Status.ACTIVE).isPresent();
    }

    public Optional<Account> find(Key key) {
        return db.sql("""
                        SELECT status, receiver, receiver_type, secret_ref, masked_reference FROM provider_account
                        WHERE platform_code = ? AND pp_provider_id = ? AND gateway = ? AND purpose = ?""")
                .params(key.platformCode(), key.providerId(), key.gateway(), key.purpose().name())
                .query((rs, row) -> new Account(key, Status.valueOf(rs.getString("status")),
                        rs.getString("receiver"), rs.getString("receiver_type"), rs.getString("secret_ref"),
                        rs.getString("masked_reference")))
                .optional();
    }
}
