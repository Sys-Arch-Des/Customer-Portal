package vn.rmit.roomscanner.cp.membership.repository;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

//{@code membership_customer}: the customers Identity has activated. */
@Repository
public class CustomerRepository {
    private final JdbcClient db;

    public CustomerRepository(JdbcClient db) {
        this.db = db;
    }

    // Identity may announce a customer more than once; the first row stays.
    public void add(UUID customerId, Instant activatedAt) {
        db.sql("""
                        INSERT INTO membership_customer (customer_id, activated_at) VALUES (?, ?)
                        ON CONFLICT (customer_id) DO NOTHING""")
                .params(customerId, activatedAt.atOffset(ZoneOffset.UTC)).update();
    }

    public boolean exists(UUID customerId) {
        return db.sql("SELECT EXISTS (SELECT 1 FROM membership_customer WHERE customer_id = ?)")
                .param(customerId).query(Boolean.class).single();
    }
}
