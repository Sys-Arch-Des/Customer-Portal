package vn.rmit.roomscanner.cp.membership.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.Subscription;
import vn.rmit.roomscanner.cp.membership.domain.SubscriptionStatus;

//{@code membership_plan} and {@code membership_subscription}. Callers hold a transaction when they lock or write.
@Repository
public class MembershipRepository {
    //An open purchase and its latest payment attempt. {@code attemptNo} 0 means none was started. */
    public record Attempt(UUID subscriptionId, UUID customerId, long amountMinor, String currency, int attemptNo,
                          Instant payBy) {
    }

    private static final String COLUMNS = """
            subscription_id, customer_id, plan_code, amount_minor, currency, status, payment_id, period_start,
            period_end, expired_at""";

    private final JdbcClient db;

    public MembershipRepository(JdbcClient db) {
        this.db = db;
    }

    //The plan, if it is on sale. */
    public Optional<MembershipPlan> findPlanOnSale(String planCode) {
        return plan("SELECT * FROM membership_plan WHERE plan_code = ? AND is_active", planCode);
    }

    //The plan of an existing purchase, also after it was taken off sale. */
    public Optional<MembershipPlan> findPlan(String planCode) {
        return plan("SELECT * FROM membership_plan WHERE plan_code = ?", planCode);
    }

    private Optional<MembershipPlan> plan(String sql, String planCode) {
        return db.sql(sql)
                .param(planCode)
                .query((rs, row) -> new MembershipPlan(rs.getString("plan_code"), rs.getString("name"),
                        rs.getLong("price_minor"), rs.getString("currency"), rs.getInt("duration_months")))
                .optional();
    }

    // The subscription that makes the customer Premium at {@code now}. Empty means Standard.
    public Optional<Subscription> findEffective(UUID customerId, Instant now) {
        return db.sql("SELECT " + COLUMNS + " FROM membership_subscription "
                        + "WHERE customer_id = ? AND status = 'ACTIVE' AND period_start <= ? AND period_end > ?")
                .params(customerId, utc(now), utc(now)).query(MembershipRepository::row).optional();
    }

    // The customer's purchase that is not paid yet (at most one, index {@code membership_one_pending}).
    public Optional<Subscription> findPending(UUID customerId) {
        return db.sql("SELECT " + COLUMNS + " FROM membership_subscription "
                        + "WHERE customer_id = ? AND status = 'PENDING'")
                .params(customerId).query(MembershipRepository::row).optional();
    }

    public Optional<Subscription> lock(UUID subscriptionId) {
        return db.sql("SELECT " + COLUMNS + " FROM membership_subscription WHERE subscription_id = ? FOR UPDATE")
                .params(subscriptionId).query(MembershipRepository::row).optional();
    }

    //The customer's {@code ACTIVE} row, also when its period has ended and the expiry job has not run yet. */
    public Optional<Subscription> lockActive(UUID customerId) {
        return db.sql("SELECT " + COLUMNS + " FROM membership_subscription "
                        + "WHERE customer_id = ? AND status = 'ACTIVE' FOR UPDATE")
                .params(customerId).query(MembershipRepository::row).optional();
    }

    //Active subscriptions whose period has ended. Another instance's sweep skips the rows locked here. */
    public List<Subscription> lockEnded(Instant now, int limit) {
        return db.sql("SELECT " + COLUMNS + " FROM membership_subscription "
                        + "WHERE status = 'ACTIVE' AND period_end <= ? ORDER BY period_end LIMIT ? "
                        + "FOR UPDATE SKIP LOCKED")
                .params(utc(now), limit).query(MembershipRepository::row).list();
    }

    // Opens a purchase at the plan's price. {@code false} when the customer already has an open one.
    public boolean insertPending(UUID subscriptionId, UUID customerId, MembershipPlan plan) {
        return db.sql("""
                        INSERT INTO membership_subscription (subscription_id, customer_id, plan_code, amount_minor,
                            currency, status)
                        VALUES (?, ?, ?, ?, ?, 'PENDING')
                        ON CONFLICT (customer_id) WHERE status = 'PENDING' DO NOTHING""")
                .params(subscriptionId, customerId, plan.code(), plan.priceMinor(), plan.currency())
                .update() == 1;
    }

    // {@code PENDING → ACTIVE}. {@code false} when the purchase is not pending, for example on a repeated event.
    public boolean activate(UUID subscriptionId, UUID paymentId, Instant periodStart, Instant periodEnd) {
        return db.sql("""
                        UPDATE membership_subscription
                        SET status = 'ACTIVE', payment_id = ?, period_start = ?, period_end = ?, updated_at = now()
                        WHERE subscription_id = ? AND status = 'PENDING'""")
                .params(paymentId, utc(periodStart), utc(periodEnd), subscriptionId).update() == 1;
    }

    // {@code ACTIVE → EXPIRED} once the period has ended. {@code false} when it has not, or was already expired.
    public boolean expire(UUID subscriptionId, Instant now) {
        return db.sql("""
                        UPDATE membership_subscription
                        SET status = 'EXPIRED', expired_at = ?, updated_at = now()
                        WHERE subscription_id = ? AND status = 'ACTIVE' AND period_end <= ?""")
                .params(utc(now), subscriptionId, utc(now)).update() == 1;
    }

    //Locks the customer's open purchase, so two requests never start two attempts. */
    public Optional<Attempt> lockAttempt(UUID customerId) {
        return db.sql("""
                        SELECT subscription_id, customer_id, amount_minor, currency, attempt_no, pay_by
                        FROM membership_subscription
                        WHERE customer_id = ? AND status = 'PENDING' FOR UPDATE""")
                .params(customerId)
                .query((rs, row) -> new Attempt(rs.getObject("subscription_id", UUID.class),
                        rs.getObject("customer_id", UUID.class), rs.getLong("amount_minor"), rs.getString("currency"),
                        rs.getInt("attempt_no"), instant(rs, "pay_by")))
                .optional();
    }

    //Starts the next attempt of a purchase locked by {@link #lockAttempt}. */
    public Attempt nextAttempt(Attempt current, Instant payBy) {
        db.sql("""
                        UPDATE membership_subscription SET attempt_no = ?, pay_by = ?, updated_at = now()
                        WHERE subscription_id = ?""")
                .params(current.attemptNo() + 1, utc(payBy), current.subscriptionId()).update();
        return new Attempt(current.subscriptionId(), current.customerId(), current.amountMinor(), current.currency(),
                current.attemptNo() + 1, payBy);
    }

    private static Subscription row(ResultSet rs, int rowNumber) throws SQLException {
        return new Subscription(rs.getObject("subscription_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getString("plan_code"), rs.getLong("amount_minor"), rs.getString("currency"),
                SubscriptionStatus.valueOf(rs.getString("status")), rs.getObject("payment_id", UUID.class),
                instant(rs, "period_start"), instant(rs, "period_end"), instant(rs, "expired_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
