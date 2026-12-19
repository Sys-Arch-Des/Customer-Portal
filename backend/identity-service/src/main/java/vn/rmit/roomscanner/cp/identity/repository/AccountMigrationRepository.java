package vn.rmit.roomscanner.cp.identity.repository;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.identity.domain.AccountSnapshot;

@Repository
public class AccountMigrationRepository {
    //Locks the account row: login, refresh and other edits for this account wait until the move ends
    public Optional<AccountSnapshot> lockSnapshot(AccountShard shard, UUID userId) {
        Optional<Map<String, Object>> account = shard.jdbc()
                .sql("SELECT * FROM user_account WHERE user_id = :userId AND status = 'ACTIVE' FOR UPDATE")
                .param("userId", userId)
                .query()
                .listOfRows()
                .stream()
                .findFirst();
        if (account.isEmpty()) {
            return Optional.empty();
        }
        String claim = shard.jdbc().sql("SELECT claimed_by FROM registration_claim WHERE user_id = :userId")
                .param("userId", userId)
                .query(String.class)
                .optional()
                .orElse(null);
        return Optional.of(new AccountSnapshot(account.get(), rows(shard, "auth_session", userId),
                rows(shard, "account_token", userId), rows(shard, "login_failure", userId), claim));
    }

    //True if the shard holds the account. Locks the row, so it waits for a move that is still running.
    public boolean lockAccount(AccountShard shard, UUID userId) {
        return shard.jdbc().sql("SELECT user_id FROM user_account WHERE user_id = :userId FOR UPDATE")
                .param("userId", userId)
                .query(UUID.class)
                .optional()
                .isPresent();
    }

    //Writes the account first, then the rows that reference it
    public void insertSnapshot(AccountShard shard, AccountSnapshot snapshot) {
        insert(shard, "user_account", snapshot.account());
        snapshot.sessions().forEach(row -> insert(shard, "auth_session", row));
        snapshot.tokens().forEach(row -> insert(shard, "account_token", row));
        for (Map<String, Object> failure : snapshot.loginFailures()) {
            Map<String, Object> row = new LinkedHashMap<>(failure);
            row.remove("failure_id");   // GENERATED ALWAYS: the target shard numbers it
            insert(shard, "login_failure", row);
        }
        if (snapshot.registrationClaim() != null) {
            shard.jdbc().sql("INSERT INTO registration_claim (user_id, claimed_by) VALUES (:userId, :by)")
                    .param("userId", snapshot.account().get("user_id"))
                    .param("by", snapshot.registrationClaim())
                    .update();
        }
    }

    //Removes the account from a shard. Sessions, tokens and login failures go with it (ON DELETE CASCADE).
    public void deleteFromShard(AccountShard shard, UUID userId) {
        shard.jdbc().sql("DELETE FROM user_account WHERE user_id = :userId").param("userId", userId).update();
        shard.jdbc().sql("DELETE FROM registration_claim WHERE user_id = :userId").param("userId", userId).update();
    }

    private static List<Map<String, Object>> rows(AccountShard shard, String table, UUID userId) {
        return shard.jdbc().sql("SELECT * FROM " + table + " WHERE user_id = :userId")
                .param("userId", userId)
                .query()
                .listOfRows();
    }

    private static void insert(AccountShard shard, String table, Map<String, Object> row) {
        String columns = String.join(", ", row.keySet());
        String values = row.keySet().stream().map(column -> ":" + column).collect(Collectors.joining(", "));
        shard.jdbc().sql("INSERT INTO " + table + " (" + columns + ") VALUES (" + values + ")")
                .params(row)
                .update();
    }
}
