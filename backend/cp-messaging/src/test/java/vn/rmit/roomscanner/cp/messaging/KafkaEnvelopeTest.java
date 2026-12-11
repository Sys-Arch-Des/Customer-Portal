package vn.rmit.roomscanner.cp.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class KafkaEnvelopeTest {

    @Test
    void resendKeepsCorrelationIdAndChangesMessageId() {
        KafkaEnvelope<String> first = KafkaEnvelope.request("booking.create.request", "order-123");
        KafkaEnvelope<String> second = first.resend();

        assertThat(second.correlationId()).isEqualTo(first.correlationId());
        assertThat(second.messageId()).isNotEqualTo(first.messageId());
        assertThat(second.attempt()).isEqualTo(2);
    }

    @Test
    void replyCopiesCorrelationIdAndAttempt() {
        KafkaEnvelope<String> request = KafkaEnvelope.request("booking.create.request", "order-123").resend();
        KafkaEnvelope<String> reply = request.reply("booking.create.response", "ACCEPTED");

        assertThat(reply.correlationId()).isEqualTo(request.correlationId());
        assertThat(reply.attempt()).isEqualTo(request.attempt());
    }

    @Test
    void allowsThreeResendsOnly() {
        assertThat(RetryPolicy.canResend(3)).isTrue();
        assertThat(RetryPolicy.canResend(4)).isFalse();
    }
}
