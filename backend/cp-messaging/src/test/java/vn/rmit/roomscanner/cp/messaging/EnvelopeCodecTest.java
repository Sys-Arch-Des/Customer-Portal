package vn.rmit.roomscanner.cp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec.InvalidEnvelopeException;

class EnvelopeCodecTest {

    private final EnvelopeCodec codec = new EnvelopeCodec();

    @Test
    void encodesTheSixContractFieldsWithAnIsoTimestamp() throws Exception {
        KafkaEnvelope<Map<String, String>> request =
                KafkaEnvelope.request("booking.create.request", Map.of("orderId", "ord-1"));

        JsonNode json = EnvelopeCodec.defaultMapper().readTree(codec.encode(request));

        assertThat(json.fieldNames()).toIterable()
                .containsExactlyInAnyOrder("messageId", "correlationId", "type", "timestamp", "attempt", "payload");
        assertThat(json.get("timestamp").asText()).matches("\\d{4}-\\d{2}-\\d{2}T.*Z");
        assertThat(json.get("attempt").asInt()).isEqualTo(1);
        assertThat(json.at("/payload/orderId").asText()).isEqualTo("ord-1");
    }

    @Test
    void decodesWhatItEncodes() {
        KafkaEnvelope<Map<String, String>> request =
                KafkaEnvelope.request("booking.create.request", Map.of("orderId", "ord-1"));

        KafkaEnvelope<JsonNode> decoded = codec.decode(codec.encode(request));

        assertThat(decoded.messageId()).isEqualTo(request.messageId());
        assertThat(decoded.correlationId()).isEqualTo(request.correlationId());
        assertThat(decoded.timestamp()).isEqualTo(request.timestamp());
        assertThat(decoded.payload().get("orderId").asText()).isEqualTo("ord-1");
    }

    @Test
    void omitsAttemptOnEventsAndIgnoresUnknownFields() {
        String json = codec.encode(KafkaEnvelope.event("booking.outcome.changed", "corr-1", Map.of("v", 1)));
        assertThat(json).doesNotContain("attempt");

        String withExtraField = json.replace("{\"messageId\"", "{\"schemaVersion\":2,\"messageId\"");
        assertThat(codec.decode(withExtraField).type()).isEqualTo("booking.outcome.changed");
    }

    @Test
    void replyPayloadHasEitherDataOrErrorOnTheWire() {
        String ok = codec.encode(KafkaEnvelope.request("t.request", Map.of()).reply("t.response",
                ReplyPayload.ok(Map.of("quoteId", "q-1"))));
        String failed = codec.encode(KafkaEnvelope.request("t.request", Map.of()).reply("t.response",
                ReplyPayload.failed(new ReplyError("FORBIDDEN", "not your order", false))));

        assertThat(codec.decode(ok).payload().fieldNames()).toIterable().containsExactly("data");
        assertThat(codec.decode(failed).payload().fieldNames()).toIterable().containsExactly("error");
        assertThat(codec.decode(failed).payload().at("/error/code").asText()).isEqualTo("FORBIDDEN");
    }

    @Test
    void rejectsMessagesThatAreNotContractEnvelopes() {
        assertThatThrownBy(() -> codec.decode("not json")).isInstanceOf(InvalidEnvelopeException.class);
        assertThatThrownBy(() -> codec.decode("""
                {"messageId":"m","type":"t","timestamp":"2026-12-11T00:00:00Z","attempt":1,"payload":{}}
                """)).isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("correlationId");
        assertThatThrownBy(() -> codec.decode("""
                {"messageId":"m","correlationId":"c","type":"t","timestamp":"2026-12-11T00:00:00Z","payload":"x"}
                """)).isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("payload");
        assertThatThrownBy(() -> codec.decode("""
                {"messageId":"m","correlationId":"c","type":"t","timestamp":"2026-12-11T00:00:00Z","attempt":0,
                 "payload":{}}
                """)).isInstanceOf(InvalidEnvelopeException.class).hasMessageContaining("attempt");
    }
}
