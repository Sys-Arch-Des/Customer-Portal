package vn.rmit.roomscanner.cp.messaging;

/**
 * One-way message from the contract's operation index: the receiver stores it durably and sends no business reply.
 *
 * @param id    contract ID, e.g. {@code CP-01}
 * @param topic topic the event is published to
 * @param type  envelope {@code type}
 */
public record KafkaEvent(String id, String topic, String type) {

    public KafkaEvent {
        if (id == null || id.isBlank() || topic == null || topic.isBlank() || type == null || type.isBlank()) {
            throw new IllegalArgumentException("KafkaEvent id, topic and type are required");
        }
    }
}
