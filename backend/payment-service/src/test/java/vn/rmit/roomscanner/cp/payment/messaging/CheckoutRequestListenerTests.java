package vn.rmit.roomscanner.cp.payment.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static vn.rmit.roomscanner.cp.messaging.InternalOperations.PAYMENT_CHECKOUT;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.CheckoutRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Money;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;

//payment.checkout.request: what the caller gets back on the reply topic
class CheckoutRequestListenerTests {
    private static final Instant PAY_BY = Instant.parse("2099-01-01T00:00:00Z");

    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final CheckoutService checkouts = mock(CheckoutService.class);
    private final CheckoutRequest membership = new CheckoutRequest("MEMBERSHIP", UUID.randomUUID(), UUID.randomUUID(),
            "membership-attempt-1", "PAYPAL", new Money(10_000L, "USD"), PAY_BY);

    private String replyTopic;
    private String replyKey;
    private JsonNode reply;

    private final EnvelopeSender sender = (topic, key, envelope) -> {
        replyTopic = topic;
        replyKey = key;
        reply = codec.toTree(envelope);
        return CompletableFuture.completedFuture(null);
    };

    @Test
    void repliesWithTheCheckoutUnderTheSameCorrelationId() {
        UUID paymentId = UUID.randomUUID();
        when(checkouts.start(membership)).thenReturn(new Checkout(paymentId, "PAYPAL", "PAYER_ACTION_REQUIRED",
                "https://paypal.example/checkout", PAY_BY));
        KafkaEnvelope<CheckoutRequest> request = KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), membership);

        receive(request);

        assertThat(replyTopic).isEqualTo("rs.cp.payment.checkout.response");
        assertThat(replyKey).isEqualTo("purchase-key");
        assertThat(reply.path("type").asText()).isEqualTo("payment.checkout.response");
        assertThat(reply.path("correlationId").asText()).isEqualTo(request.correlationId());
        assertThat(reply.at("/payload/data/cpPaymentId").asText()).isEqualTo(paymentId.toString());
        assertThat(reply.at("/payload/data/checkoutUrl").asText()).isEqualTo("https://paypal.example/checkout");
        assertThat(reply.path("payload").has("error")).isFalse();
    }

    @Test
    void aRefusalKeepsItsCodeAndWhetherToRetry() {
        when(checkouts.start(any()))
                .thenThrow(new PaymentException(HttpStatus.CONFLICT, "PAYMENT_ALREADY_SUCCEEDED", "Already paid."))
                .thenThrow(PaymentException.unavailable("PAYMENT_PROVIDER_UNAVAILABLE", "Try again."));

        receive(KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), membership));
        assertError("PAYMENT_ALREADY_SUCCEEDED", false);

        receive(KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), membership));
        assertError("PAYMENT_PROVIDER_UNAVAILABLE", true);
    }

    @Test
    void anUnexpectedFailureIsRetryableAndHidesItsCause() {
        when(checkouts.start(any())).thenThrow(new IllegalStateException("secret database detail"));

        receive(KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), membership));

        assertError("TEMPORARILY_UNAVAILABLE", true);
        assertThat(reply.toString()).doesNotContain("secret database detail");
    }

    @Test
    void aMalformedPayloadIsRefusedAndOtherMessagesAreSkipped() {
        receive(KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), Map.of("purposeRefId", "not-a-uuid")));
        assertError("VALIDATION_ERROR", false);

        reply = null;
        receive(KafkaEnvelope.request("another.request", membership));
        listener(sender).onRequest(record("not json"));

        assertThat(reply).isNull();
        verifyNoInteractions(checkouts);
    }

    @Test
    void aReplyThatIsNotPublishedFailsTheRecordSoKafkaRedeliversIt() {
        EnvelopeSender offline = (topic, key, envelope) ->
                CompletableFuture.failedFuture(new IllegalStateException("broker unavailable"));

        assertThatThrownBy(() -> listener(offline).onRequest(
                record(codec.encode(KafkaEnvelope.request(PAYMENT_CHECKOUT.requestType(), membership)))))
                .isInstanceOf(CompletionException.class);
    }

    private void receive(KafkaEnvelope<?> request) {
        listener(sender).onRequest(record(codec.encode(request)));
    }

    private CheckoutRequestListener listener(EnvelopeSender target) {
        return new CheckoutRequestListener(new InternalResponder(codec, target), checkouts);
    }

    private static ConsumerRecord<String, String> record(String json) {
        return new ConsumerRecord<>(PAYMENT_CHECKOUT.requestTopic(), 0, 0, "purchase-key", json);
    }

    private void assertError(String code, boolean retryable) {
        assertThat(reply.at("/payload/error/code").asText()).isEqualTo(code);
        assertThat(reply.at("/payload/error/retryable").asBoolean()).isEqualTo(retryable);
        assertThat(reply.path("payload").has("data")).isFalse();
    }
}
