package vn.rmit.roomscanner.cp.membership.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Money;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.Checkout;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRefused;
import vn.rmit.roomscanner.cp.membership.service.PaymentCheckouts.CheckoutRequest;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyCorrelator;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

//payment.checkout.request as Membership sends it, with Payment's reply played in memory
class MembershipCheckoutMessagingTests {
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final ReplyCorrelator correlator = new ReplyCorrelator(codec);
    private final CheckoutRequest request = new CheckoutRequest("MEMBERSHIP", UUID.randomUUID(), UUID.randomUUID(),
            "membership-attempt-1", "PAYPAL", new Money(10_000, "USD"), Instant.parse("2099-01-01T00:00:00Z"));

    private ReplyPayload<Checkout> answer;
    private String topic;
    private String key;
    private JsonNode sent;

    private final EnvelopeSender payment = (sentTopic, sentKey, envelope) -> {
        topic = sentTopic;
        key = sentKey;
        sent = codec.toTree(envelope);
        if (answer != null) {
            correlator.onReply(codec.encode(envelope.reply("payment.checkout.response", answer)));
        }
        return CompletableFuture.completedFuture(null);
    };
    private final RequestReplyClient client = new RequestReplyClient(payment, correlator, codec, RetryPolicy.DEFAULT);

    @AfterEach
    void close() {
        client.close();
    }

    @Test
    void returnsPaymentsCheckout() {
        Checkout checkout = new Checkout(UUID.randomUUID(), "PAYPAL", "PAYER_ACTION_REQUIRED",
                "https://www.sandbox.paypal.com/checkoutnow?token=ORDER-1", request.payBy());
        answer = ReplyPayload.ok(checkout);

        assertThat(checkouts(Duration.ofSeconds(5)).open(request)).isEqualTo(checkout);

        assertThat(topic).isEqualTo("rs.cp.payment.checkout.request");
        assertThat(key).isEqualTo(request.purposeRefId().toString());
        assertThat(sent.path("type").asText()).isEqualTo("payment.checkout.request");
        assertThat(sent.at("/payload/purpose").asText()).isEqualTo("MEMBERSHIP");
        assertThat(sent.at("/payload/amount/amount").asLong()).isEqualTo(10_000);
    }

    @Test
    void aDefinitiveErrorIsARefusalAndARetryableOneIsNot() {
        answer = ReplyPayload.failed(new ReplyError("PAYMENT_ATTEMPT_CLOSED", "Cancelled.", false));
        assertThatThrownBy(() -> checkouts(Duration.ofSeconds(5)).open(request))
                .isInstanceOfSatisfying(CheckoutRefused.class,
                        refused -> assertThat(refused.code()).isEqualTo("PAYMENT_ATTEMPT_CLOSED"));

        answer = ReplyPayload.failed(new ReplyError("TEMPORARILY_UNAVAILABLE", "Try again.", true));
        assertUnavailable(Duration.ofSeconds(5));
    }

    @Test
    void silenceIsAnUnknownOutcomeWithinTheTimeout() {
        assertUnavailable(Duration.ofMillis(200));
    }

    private void assertUnavailable(Duration timeout) {
        assertThatThrownBy(() -> checkouts(timeout).open(request))
                .isInstanceOfSatisfying(MembershipException.class,
                        error -> assertThat(error.code()).isEqualTo("PAYMENT_TEMPORARILY_UNAVAILABLE"));
    }

    private KafkaPaymentCheckouts checkouts(Duration timeout) {
        return new KafkaPaymentCheckouts(client, timeout);
    }
}
