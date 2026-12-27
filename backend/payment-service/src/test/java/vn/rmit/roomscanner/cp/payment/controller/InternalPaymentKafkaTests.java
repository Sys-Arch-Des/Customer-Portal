package vn.rmit.roomscanner.cp.payment.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.kafka.annotation.EnableKafka;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.ConcurrentKafkaListenerContainerFactory;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.testcontainers.kafka.KafkaContainer;

import com.fasterxml.jackson.databind.JsonNode;
import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;
import vn.rmit.roomscanner.cp.payment.dto.Payments.BookingPaymentRequest;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Checkout;
import vn.rmit.roomscanner.cp.payment.dto.Payments.Refund;
import vn.rmit.roomscanner.cp.payment.service.CheckoutService;
import vn.rmit.roomscanner.cp.payment.service.RefundService;

class InternalPaymentKafkaTests {
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final CheckoutService checkout = mock(CheckoutService.class);
    private final RefundService refund = mock(RefundService.class);

    @EnableKafka
    static class Replies {
        final LinkedBlockingQueue<String> received = new LinkedBlockingQueue<>();

        @KafkaListener(topics = {"rs.cp.payment.checkout.response", "rs.cp.payment.refund.response"}, groupId = "test")
        public void collect(String raw) {
            received.add(raw);
        }
    }

    @Test
    void checkoutPartitionsProgressIndependentlyAndRefundsKeepTheirBusinessKey() throws Exception {
        try (var broker = new KafkaContainer("apache/kafka:4.1.1");
             var context = new AnnotationConfigApplicationContext()) {
            broker.start();
            Map<String, Object> config = Map.of("bootstrap.servers", broker.getBootstrapServers(),
                    "auto.offset.reset", "earliest");
            var pay = InternalCalls.CHECKOUT;
            var reverse = InternalCalls.REFUND;
            try (var admin = Admin.create(config)) {
                admin.createTopics(List.of(pay.requestTopic(), pay.replyTopic(), reverse.requestTopic(),
                        reverse.replyTopic()).stream().map(t -> new NewTopic(t, 3, (short) 1)).toList()).all().get();
            }
            var factory = new ConcurrentKafkaListenerContainerFactory<String, String>();
            factory.setConsumerFactory(new DefaultKafkaConsumerFactory<>(config, new StringDeserializer(), new StringDeserializer()));
            context.registerBean("kafkaListenerContainerFactory", ConcurrentKafkaListenerContainerFactory.class, () -> factory);
            var producer = new DefaultKafkaProducerFactory<>(config, new StringSerializer(), new StringSerializer());
            context.registerBean(DefaultKafkaProducerFactory.class, () -> producer);
            var kafka = new KafkaTemplate<>(producer);
            var rpc = new InternalResponder(codec, (topic, key, message) ->
                    kafka.send(topic, key, codec.encode(message)).thenApply(sent -> null));
            context.register(Replies.class);
            context.registerBean(InternalPaymentHandler.class, () -> new InternalPaymentHandler(rpc, checkout, refund));
            context.refresh();
            var replies = context.getBean(Replies.class);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var id = UUID.randomUUID();
            when(checkout.startBookingPayment(any())).thenAnswer(call -> {
                BookingPaymentRequest request = call.getArgument(0);
                if ("slow".equals(request.attemptKey())) {
                    entered.countDown();
                    if (!release.await(12, TimeUnit.SECONDS)) throw new IllegalStateException("test timeout");
                }
                if ("invalid".equals(request.attemptKey())) throw PaymentException.invalid("attemptKey", "invalid");
                return new Checkout(id, "PAYPAL", "PENDING", "https://example.test", null);
            });

            // Warm up the listeners before measuring the five-second checkout deadline.
            when(refund.refund(any(), any())).thenReturn(new Refund("op", id, "SUCCEEDED", "ref", null))
                    .thenThrow(PaymentException.notFound());
            var body = Map.of("paymentId", id, "request", Map.of("operationId", "op"));
            for (int status : List.of(200, 404)) {
                kafka.send(reverse.requestTopic(), codec.encode(KafkaEnvelope.request(reverse.requestType(), "r" + status, body)));
                var data = reply(replies, "r" + status, status, 20);
                if (status == 200) assertThat(data.path("refundReference").asText()).isEqualTo("ref");
            }
            verify(refund, times(2)).refund(eq(id), argThat(r -> "op".equals(r.operationId())));

            var stale = new KafkaEnvelope<>("old", "expired", pay.requestType(), Instant.now().minusSeconds(10),
                    1, Map.of("attemptKey", "expired"));
            kafka.send(pay.requestTopic(), 0, "expired", codec.encode(stale));
            try {
                send(kafka, "slow", 0);
                assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();
                send(kafka, "fast", 1);
                assertThat(reply(replies, "fast", 200, 4).path("cpPaymentId").asText()).isEqualTo(id.toString());
            } finally {
                release.countDown();
            }
            reply(replies, "slow", 200, 5);
            send(kafka, "invalid", 2);
            reply(replies, "invalid", 400, 5);
            verify(checkout, times(3)).startBookingPayment(any());
        }
    }

    private void send(KafkaTemplate<String, String> kafka, String key, int partition) {
        var op = InternalCalls.CHECKOUT;
        kafka.send(op.requestTopic(), partition, key, codec.encode(KafkaEnvelope.request(op.requestType(), key,
                Map.of("orderId", UUID.randomUUID(), "attemptKey", key))));
    }

    private JsonNode reply(Replies replies, String key, int status, int seconds) throws InterruptedException {
        var raw = replies.received.poll(seconds, TimeUnit.SECONDS);
        assertThat(raw).as("reply for %s", key).isNotNull();
        var response = codec.decode(raw);
        assertThat(response.correlationId()).isEqualTo(key);
        var data = response.payload().path("data");
        assertThat(data.path("status").asInt()).isEqualTo(status);
        return data.path("body");
    }
}
