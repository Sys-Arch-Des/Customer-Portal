package vn.rmit.roomscanner.cp.messaging;

/**
 * One request/reply operation from the contract's Kafka operation index (CP contract §3).
 * Every request has a send topic and a reply topic; the reply is matched to the request by correlationId.
 *
 * @param id           contract ID, e.g. {@code PP-04}
 * @param requestTopic topic the first message is published to
 * @param requestType  envelope {@code type} of the request
 * @param replyTopic   topic the reply is published to
 * @param replyType    envelope {@code type} of the reply
 */
public record KafkaOperation(String id, String requestTopic, String requestType, String replyTopic, String replyType) {

    public KafkaOperation {
        requireText(id, "id");
        requireText(requestTopic, "requestTopic");
        requireText(requestType, "requestType");
        requireText(replyTopic, "replyTopic");
        requireText(replyType, "replyType");
        if (requestTopic.equals(replyTopic)) {
            throw new IllegalArgumentException(id + ": request and reply must use different topics");
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("KafkaOperation." + name + " is required");
        }
    }
}
