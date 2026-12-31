package vn.rmit.roomscanner.cp.booking.service;

import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Machine 5 only. The booking transaction persists each call with its original key and correlation. */
@Repository
public class PmsDispatch {
    public static final String ORIGIN = "platform-14";
    public static final String IN = "rs.pms.in." + ORIGIN + ".";
    public static final String OUT = "rs.pms.out." + ORIGIN + ".";
    public static final String REFUND = "pms.payment.operation";
    public static final String RESULT = REFUND + ".result";
    public static final String ACK = REFUND + ".response";
    public static final String OUTCOME = "pms.booking.outcome.changed";

    private final JdbcClient db;
    private final ObjectMapper json;

    public PmsDispatch(JdbcClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    public record Call(UUID id, String kind, UUID businessId, String key, JsonNode payload, int attempts) {
        boolean request() { return businessId != null; }
        String type() { return request() ? "pms.booking." + kind + ".request" : kind; }
        String topic() { return request() ? IN + "request" : ACK.equals(kind) ? OUT + "response" : IN + "events"; }
    }

    boolean firstDelivery(String messageId) {
        return db.sql("INSERT INTO pms_inbox(message_id) VALUES (?) ON CONFLICT DO NOTHING")
                .param(messageId).update() == 1;
    }

    void enqueue(String kind, UUID businessId, String key, JsonNode payload) {
        db.sql("""
                INSERT INTO pms_dispatch(id, kind, business_id, kafka_key, payload)
                VALUES (?, ?, ?, ?, CAST(? AS jsonb)) ON CONFLICT DO NOTHING
                """).params(UUID.randomUUID(), kind, businessId, key, payload.toString()).update();
    }

    Call lock(UUID id) {
        return db.sql("SELECT * FROM pms_dispatch WHERE id = ? FOR UPDATE").param(id)
                .query((rs, i) -> {
                    try {
                        return new Call(id, rs.getString("kind"), rs.getObject("business_id", UUID.class),
                                rs.getString("kafka_key"), json.readTree(rs.getString("payload")), rs.getInt("attempts"));
                    } catch (java.io.IOException invalid) {
                        throw new IllegalStateException(invalid);
                    }
                }).optional().orElse(null);
    }

    Call due() {
        return db.sql("""
                SELECT id FROM pms_dispatch WHERE due_at <= now()
                ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """).query(UUID.class).optional().map(this::lock).orElse(null);
    }

    void claim(Call call) {
        db.sql("UPDATE pms_dispatch SET attempts = attempts + 1, due_at = now() + interval '8 seconds' WHERE id = ?")
                .param(call.id()).update();
    }

    void finish(Call call) {
        db.sql("DELETE FROM pms_dispatch WHERE id = ?").param(call.id()).update();
    }
}
