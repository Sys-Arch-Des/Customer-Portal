package vn.rmit.roomscanner.cp.payment.repository;

import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code payment_gateway_event}: verified webhook deliveries, deduplicated by the PSP's event ID. */
@Repository
public class GatewayEventRepository {

    private final JdbcClient db;

    public GatewayEventRepository(JdbcClient db) {
        this.db = db;
    }

    /** Records the delivery once and tells whether it still needs processing. */
    public boolean recordAndCheckPending(String gateway, String eventId, String eventType, String resourceId) {
        db.sql("""
                        INSERT INTO payment_gateway_event (gateway, event_id, event_type, resource_id)
                        VALUES (?, ?, ?, ?)
                        ON CONFLICT DO NOTHING""")
                .params(gateway, eventId, eventType, resourceId).update();
        return db.sql("SELECT processed_at IS NULL FROM payment_gateway_event WHERE gateway = ? AND event_id = ?")
                .params(gateway, eventId).query(Boolean.class).single();
    }

    public void markProcessed(String gateway, String eventId, UUID paymentId) {
        db.sql("""
                        UPDATE payment_gateway_event SET processed_at = now(), payment_id = ?
                        WHERE gateway = ? AND event_id = ?""")
                .params(paymentId, gateway, eventId).update();
    }
}
