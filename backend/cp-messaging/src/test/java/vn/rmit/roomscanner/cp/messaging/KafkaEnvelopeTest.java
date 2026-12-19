package vn.rmit.roomscanner.cp.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;

import org.junit.jupiter.api.Test;

class KafkaEnvelopeTest {

    @Test
    void resendKeepsCorrelationIdAndPayloadAndChangesMessageId() {
        KafkaEnvelope<String> first = KafkaEnvelope.request("booking.create.request", "order-123");
        KafkaEnvelope<String> second = first.resend();

        assertThat(second.correlationId()).isEqualTo(first.correlationId());
        assertThat(second.payload()).isEqualTo(first.payload());
        assertThat(second.messageId()).isNotEqualTo(first.messageId());
        assertThat(second.attempt()).isEqualTo(2);
    }

    @Test
    void replyCopiesCorrelationIdAndAttempt() {
        KafkaEnvelope<String> request = KafkaEnvelope.request("booking.create.request", "order-123").resend();
        KafkaEnvelope<String> reply = request.reply("booking.create.response", "ACCEPTED");

        assertThat(reply.correlationId()).isEqualTo(request.correlationId());
        assertThat(reply.attempt()).isEqualTo(request.attempt());
        assertThat(reply.messageId()).isNotEqualTo(request.messageId());
    }

    @Test
    void eventHasNoAttempt() {
        KafkaEnvelope<String> event = KafkaEnvelope.event("payment.operation.result", "corr-1", "SUCCEEDED");

        assertThat(event.attempt()).isNull();
        assertThat(event.correlationId()).isEqualTo("corr-1");
    }

    @Test
    void defaultPolicyIsFirstSendPlusThreeResendsAtFiveSeconds() {
        assertThat(RetryPolicy.DEFAULT.maxResends()).isEqualTo(3);
        assertThat(RetryPolicy.DEFAULT.replyTimeout()).isEqualTo(Duration.ofSeconds(5));
        assertThat(RetryPolicy.DEFAULT.maxAttempts()).isEqualTo(4);
        assertThat(RetryPolicy.DEFAULT.canResend(3)).isTrue();
        assertThat(RetryPolicy.DEFAULT.canResend(4)).isFalse();
    }
}
