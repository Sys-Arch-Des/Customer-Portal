package vn.rmit.roomscanner.cp.messaging;

/** Error object in a Kafka reply: VALIDATION_ERROR, FORBIDDEN, UNSUPPORTED_MESSAGE_TYPE, TEMPORARILY_UNAVAILABLE ... */
public record ReplyError(String code, String message, boolean retryable) {
}
