package vn.rmit.roomscanner.cp.messaging;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;

/**
 * JSON wire format for {@link KafkaEnvelope} (contract §1.3): UTF-8 JSON, UTC ISO 8601 timestamps.
 *
 * <p>The codec keeps its own mapper so the wire format does not change with a service's Jackson settings.
 * Unknown fields are ignored so PP can add fields without breaking CP consumers.
 */
public final class EnvelopeCodec {

    private static final TypeReference<KafkaEnvelope<JsonNode>> TREE_ENVELOPE = new TypeReference<>() {
    };

    private final ObjectMapper mapper;

    public EnvelopeCodec() {
        this(defaultMapper());
    }

    public EnvelopeCodec(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public static ObjectMapper defaultMapper() {
        return JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
                .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
                .build();
    }

    public String encode(KafkaEnvelope<?> envelope) {
        try {
            return mapper.writeValueAsString(envelope);
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException("Cannot serialise envelope of type " + envelope.type(), e);
        }
    }

    /** Parses and validates an envelope; the payload stays a JSON tree until the handler converts it. */
    public KafkaEnvelope<JsonNode> decode(String json) {
        KafkaEnvelope<JsonNode> envelope;
        try {
            envelope = mapper.readValue(json, TREE_ENVELOPE);
        } catch (JsonProcessingException | IllegalArgumentException e) {
            throw new InvalidEnvelopeException("Not a valid envelope JSON object", e);
        }
        if (envelope == null) {
            throw new InvalidEnvelopeException("Empty message");
        }
        require(envelope.messageId(), "messageId");
        require(envelope.correlationId(), "correlationId");
        require(envelope.type(), "type");
        if (envelope.timestamp() == null) {
            throw new InvalidEnvelopeException("Missing timestamp");
        }
        if (envelope.attempt() != null && envelope.attempt() < 1) {
            throw new InvalidEnvelopeException("attempt must start at 1");
        }
        if (envelope.payload() == null || !envelope.payload().isObject()) {
            throw new InvalidEnvelopeException("payload must be a JSON object");
        }
        return envelope;
    }

    public JsonNode toTree(Object value) {
        return mapper.valueToTree(value);
    }

    public <T> T convert(JsonNode node, Class<T> type) {
        try {
            return mapper.treeToValue(node, type);
        } catch (JsonProcessingException e) {
            throw new InvalidEnvelopeException("Payload does not match " + type.getSimpleName(), e);
        }
    }

    private static void require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new InvalidEnvelopeException("Missing " + field);
        }
    }

    /** Thrown for a message that is not a valid contract envelope. Consumers log and skip it. */
    public static final class InvalidEnvelopeException extends RuntimeException {
        public InvalidEnvelopeException(String message) {
            super(message);
        }

        public InvalidEnvelopeException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
