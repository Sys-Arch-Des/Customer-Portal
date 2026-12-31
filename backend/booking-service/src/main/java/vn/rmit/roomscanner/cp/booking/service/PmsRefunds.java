package vn.rmit.roomscanner.cp.booking.service;

import static vn.rmit.roomscanner.cp.booking.service.PmsDispatch.*;

import java.time.OffsetDateTime;
import java.util.Set;
import java.util.UUID;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;

/** One refund reservation per winner, even if two PP operation IDs arrive concurrently (§6.10). */
@Service
public class PmsRefunds {
    private final JdbcClient db;
    private final ObjectMapper json;
    private final PaidOrderRepository orders;
    private final PmsDispatch dispatch;
    private final PaymentRefunds payments;
    private final TransactionTemplate tx;

    public PmsRefunds(JdbcClient db, ObjectMapper json, PaidOrderRepository orders, PmsDispatch dispatch,
                      PaymentRefunds payments, TransactionTemplate tx) {
        this.db = db;
        this.json = json;
        this.orders = orders;
        this.dispatch = dispatch;
        this.payments = payments;
        this.tx = tx;
    }

    void accept(String key, JsonNode envelope) {
        JsonNode request = envelope.path("payload");
        ObjectNode response = json.createObjectNode().put("correlationId", envelope.path("correlationId").asText())
                .put("attempt", envelope.path("attempt").asInt());
        ObjectNode payload = response.putObject("payload");
        String error = reserve(key, request, payload);
        if (error != null) {
            payload.putObject("error").put("code", error).put("message", "Check the original refund binding.")
                    .put("retryable", "UPSTREAM_UNAVAILABLE".equals(error));
        }
        dispatch.enqueue(ACK, null, key, response);
    }

    private String reserve(String key, JsonNode data, ObjectNode payload) {
        String pp = data.path("booking").path("platformId").asText();
        if (!key.equals(data.path("operationId").textValue()) || key.isBlank() || key.length() > 128
                || !"REFUND".equals(data.path("operation").asText())
                || !ORIGIN.equals(data.path("originPlatformId").asText())
                || !Set.of("PROVIDER_CANCELLED", "CUSTOMER_CANCELLED").contains(data.path("reasonCode").asText())) {
            return "VALIDATION_ERROR";
        }
        UUID id = ReservationSnapshots.orderIdOf(data.path("orderId").asText());
        if (id == null) return "VALIDATION_ERROR";
        PaidOrder order = orders.lock(id).orElse(null);
        if (order == null || !order.shared() || !order.platformCode().equals(pp)) return "FORBIDDEN";
        Boolean replay = db.sql("""
                SELECT request = CAST(? AS jsonb) FROM pms_refund_id WHERE platform=? AND operation_id=?
                """).params(data.toString(), pp, key).query(Boolean.class).optional().orElse(null);
        if (Boolean.FALSE.equals(replay)) return "IDEMPOTENCY_CONFLICT";
        if (order.status() != OrderStatus.BOOKING_ACCEPTED) return "UPSTREAM_UNAVAILABLE";
        String expectedStatus = "CUSTOMER_CANCELLED".equals(data.path("reasonCode").asText())
                ? "CANCELLED_BY_CUSTOMER" : "CANCELLED_BY_PROVIDER";
        if (order.reservationStatus().startsWith("CANCELLED") && !expectedStatus.equals(order.reservationStatus())) {
            return "PAYMENT_MISMATCH";
        }
        if ("COMPLETED".equals(order.reservationStatus())) return "PAYMENT_MISMATCH";
        String raw = db.sql("SELECT pms_booking_id FROM booking_order WHERE booking_id=?")
                .param(id).query(String.class).single();
        if (raw == null || !raw.equals(PmsBooking.entity(data, "booking", pp))
                || !order.customerId().toString().equals(data.path("customerId").textValue())
                || !order.paymentId().toString().equals(data.path("cpPaymentId").textValue())
                || order.captureReference() == null || !PmsBooking.matches(order, data.path("amount"))) {
            return "PAYMENT_MISMATCH";
        }
        if (replay == null) {
            if (db.sql("""
                    SELECT EXISTS (SELECT 1 FROM pms_refund_id
                    WHERE payment_id=? AND request->>'reasonCode' <> ?)
                    """).params(order.paymentId(), data.path("reasonCode").asText()).query(Boolean.class).single()) {
                return "PAYMENT_MISMATCH";
            }
            db.sql("""
                    INSERT INTO pms_refund(payment_id,order_id,status) VALUES (?,?,'PENDING')
                    ON CONFLICT (payment_id) DO NOTHING
                    """).params(order.paymentId(), id).update();
            // A concurrent conflicting key on a different order rolls back this entire reservation.
            db.sql("""
                    INSERT INTO pms_refund_id(platform,operation_id,payment_id,request) VALUES (?,?,?,CAST(? AS jsonb))
                    """).params(pp, key, order.paymentId(), data.toString()).update();
        }
        State state = state(order.paymentId());
        payload.set("data", ack(key, state));
        if (!state.pending()) result(order, raw, key, state);
        return null;
    }

    private record State(String status, String reference, String failure, OffsetDateTime completed) {
        boolean pending() { return "PENDING".equals(status); }
    }

    private State state(UUID payment) {
        return db.sql("SELECT * FROM pms_refund WHERE payment_id=? FOR UPDATE").param(payment)
                .query((rs, i) -> new State(rs.getString("status"), rs.getString("reference"),
                        rs.getString("failure"), rs.getObject("completed_at", OffsetDateTime.class))).single();
    }

    private ObjectNode ack(String id, State state) {
        return json.createObjectNode().put("operationId", id).put("status", state.status())
                .put("failureCode", state.failure());
    }

    private void result(PaidOrder order, String raw, String key, State state) {
        ObjectNode body = ack(key, state).put("orderId", order.orderId().toString())
                .put("cpPaymentId", order.paymentId().toString()).put("operation", "REFUND")
                .put("providerOperationReference", state.reference()).put("completedAt", state.completed().toInstant().toString());
        body.set("booking", PmsBooking.ref(order.platformCode(), raw));
        body.putObject("amount").put("amount", order.totalMinor()).put("currency", order.currency());
        dispatch.enqueue(RESULT, null, key, body);
    }

    @Scheduled(fixedDelayString = "${cp.pms.refund-interval:2s}")
    public void runDue() {
        UUID id = tx.execute(status -> db.sql("""
                UPDATE pms_refund SET due_at=now()+interval '30 seconds'
                WHERE payment_id=(SELECT payment_id FROM pms_refund WHERE status='PENDING' AND due_at <= now()
                                  ORDER BY due_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                RETURNING order_id
                """).query(UUID.class).optional().orElse(null));
        if (id == null) return;
        PaidOrder order = orders.find(id).orElseThrow();
        // The cancellation snapshot can arrive after the request on a different partition.
        // Acknowledge and reserve immediately, but wait for that snapshot before moving money.
        if (!Set.of("CANCELLED_BY_CUSTOMER", "CANCELLED_BY_PROVIDER").contains(order.reservationStatus())) return;
        UUID payment = order.paymentId();
        String reason = db.sql("SELECT request->>'reasonCode' FROM pms_refund_id WHERE payment_id=? LIMIT 1")
                .param(payment).query(String.class).single();
        if ("CUSTOMER_CANCELLED".equals(reason) != "CANCELLED_BY_CUSTOMER".equals(order.reservationStatus())) return;
        // No database transaction spans the PSP call. Payment owns the serialised capture and stable PSP key.
        var answer = payments.refund(payment, "pms-" + payment, id,
                new Money(order.gatewayAmountMinor(), order.gatewayCurrency()), "PMS_CANCELLATION");
        if (answer.outcome() == PaymentRefunds.Outcome.PENDING) return;
        tx.executeWithoutResult(status -> {
            orders.lock(id).orElseThrow();
            if (!state(payment).pending()) return;
            db.sql("UPDATE pms_refund SET status=?, reference=?, failure=?, completed_at=now() WHERE payment_id=?")
                    .params(answer.outcome().name(), answer.reference(), answer.failureCode(), payment).update();
            State finalState = state(payment);
            String raw = db.sql("SELECT pms_booking_id FROM booking_order WHERE booking_id=?")
                    .param(id).query(String.class).single();
            db.sql("SELECT operation_id FROM pms_refund_id WHERE payment_id=?").param(payment)
                    .query(String.class).list().forEach(key -> result(order, raw, key, finalState));
        });
    }
}
