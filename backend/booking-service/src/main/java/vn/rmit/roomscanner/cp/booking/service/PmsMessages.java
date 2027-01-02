package vn.rmit.roomscanner.cp.booking.service;

import static vn.rmit.roomscanner.cp.booking.service.PmsDispatch.*;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.stereotype.Component;

/** Machine 5 envelope. The caller commits the offset only after the database transaction succeeds. */
@Component
public class PmsMessages {
    private final PmsDispatch dispatch;
    private final PmsBooking booking;
    private final PmsRefunds refunds;
    private final ObjectMapper json;

    public PmsMessages(PmsDispatch dispatch, PmsBooking booking, PmsRefunds refunds, ObjectMapper json) {
        this.dispatch = dispatch;
        this.booking = booking;
        this.refunds = refunds;
        this.json = json;
    }

    ObjectNode outgoing(Call call) {
        ObjectNode message = json.createObjectNode().put("contractVersion", "1.0")
                .put("messageId", UUID.randomUUID().toString()).put("type", call.type())
                .put("sourcePlatformId", ORIGIN).put("timestamp", Instant.now().toString());
        if (call.request()) {
            message.put("correlationId", call.id().toString()).put("attempt", call.attempts() + 1);
        } else if (ACK.equals(call.kind())) {
            message.put("correlationId", call.payload().path("correlationId").asText())
                    .put("attempt", call.payload().path("attempt").asInt());
            return message.set("payload", call.payload().path("payload"));
        }
        return message.set("payload", call.payload());
    }

    private static boolean validRequest(JsonNode msg) {
        if (!"1.0".equals(msg.path("contractVersion").textValue()) || !msg.path("payload").isObject()) return false;
        try {
            Instant.parse(msg.path("timestamp").asText());
            return true;
        } catch (DateTimeParseException invalid) {
            return false;
        }
    }

    void receive(String topic, String key, JsonNode msg) {
        if (key == null || key.isBlank() || msg == null || !"pms".equals(msg.path("sourcePlatformId").textValue())) return;
        String messageId = msg.path("messageId").textValue();
        boolean identified = messageId != null && !messageId.isBlank() && messageId.length() <= 128;
        String type = msg.path("type").textValue();
        String correlation = msg.path("correlationId").textValue();
        JsonNode number = msg.path("attempt");
        int attempt = number.asInt();
        boolean routable = correlation != null && !correlation.isBlank() && number.isIntegralNumber()
                && number.canConvertToInt() && attempt >= 1 && attempt <= 3;
        if ((OUT + "request").equals(topic) && (REFUND + ".request").equals(type)) {
            if (!routable || (identified && !dispatch.firstDelivery(messageId))) return;
            if (identified && validRequest(msg)) refunds.accept(key, msg);
            else refunds.rejectEnvelope(key, msg);
            return;
        }
        if (!identified || !"1.0".equals(msg.path("contractVersion").textValue()) || !msg.path("payload").isObject()) return;
        if ((OUT + "events").equals(topic) && OUTCOME.equals(type)) {
            if (dispatch.firstDelivery(messageId)) booking.outcome(key, msg.path("payload"), messageId);
        } else if (routable && (IN + "response").equals(topic) && type != null && type.startsWith("pms.booking.")) {
            UUID id = ReservationSnapshots.orderIdOf(correlation);
            if (id == null) return;
            Call call = dispatch.lock(id);
            if (call != null && call.request() && call.key().equals(key) && attempt <= call.attempts()
                    && ("pms.booking." + call.kind() + ".response").equals(type) && dispatch.firstDelivery(messageId)) {
                booking.reply(call, msg.path("payload"), messageId);
            }
        }
    }
}
