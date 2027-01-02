package vn.rmit.roomscanner.cp.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.Connection;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import javax.sql.DataSource;

import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.KafkaMessageListenerContainer;
import org.springframework.kafka.listener.MessageListener;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;

import com.fasterxml.jackson.databind.JsonNode;

import vn.rmit.roomscanner.cp.messaging.inbox.InboxDeduplicator;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxRelay;
import vn.rmit.roomscanner.cp.messaging.outbox.OutboxWriter;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyCorrelator;
import vn.rmit.roomscanner.cp.messaging.requestreply.ReplyListener;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestOutcome;
import vn.rmit.roomscanner.cp.messaging.requestreply.RequestReplyClient;

/**
 * M2-06 end to end on a real Kafka 4.1.1 broker (KRaft) and PostgreSQL 17, wired by the library's
 * auto-configuration exactly as a CP service gets it.
 */
@Testcontainers
@SpringBootTest(classes = MessagingIntegrationTests.TestApplication.class, properties = {
        "spring.flyway.enabled=false", // the library applies db/messaging itself
        "cp.messaging.reply-topics=" + MessagingIntegrationTests.REPLY_TOPIC,
        "cp.messaging.retry.reply-timeout=2s",
        "cp.messaging.outbox.poll-interval=100ms"})
class MessagingIntegrationTests {

    static final String REQUEST_TOPIC = "it.quote.request";
    static final String REPLY_TOPIC = "it.quote.response";
    static final String EVENT_TOPIC = "it.booking.outcome";
    static final KafkaOperation QUOTE = new KafkaOperation("IT-08", REQUEST_TOPIC, "booking.quote.request",
            REPLY_TOPIC, "booking.quote.response");

    @Container
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");

    @Container
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:17-alpine");

    @SpringBootConfiguration
    @EnableAutoConfiguration
    static class TestApplication {
    }

    record QuoteRequest(String quoteRequestId, String roomId) {
    }

    record Quote(String quoteRequestId, String quoteId) {
    }

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void createTopics() throws Exception {
        try (AdminClient admin = AdminClient.create(Map.of(
                AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            admin.createTopics(List.of(new NewTopic(REQUEST_TOPIC, 3, (short) 1), new NewTopic(REPLY_TOPIC, 3,
                    (short) 1), new NewTopic(EVENT_TOPIC, 1, (short) 1))).all().get(30, TimeUnit.SECONDS);
        }
    }

    @Autowired
    private RequestReplyClient client;
    @Autowired
    private ReplyListener replyListener;
    @Autowired
    private OutboxWriter outbox;
    @Autowired
    private InboxDeduplicator inbox;
    @Autowired
    private EnvelopeCodec codec;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;
    @Autowired
    private ConsumerFactory<String, String> consumerFactory;
    @Autowired
    private OutboxRelay relay;
    @Autowired
    private EnvelopeSender sender;
    @Autowired
    private DataSource dataSource;

    /** Stands in for PP: records every request and replies only when {@link #answer} says so. */
    private KafkaMessageListenerContainer<String, String> responder;
    private final List<KafkaEnvelope<JsonNode>> requestsSeenByPp = new CopyOnWriteArrayList<>();
    private final Map<String, Instant> requestArrivedAtPp = new ConcurrentHashMap<>();
    private volatile Predicate<KafkaEnvelope<JsonNode>> answer = request -> true;
    private volatile boolean answerWithError;
    private volatile String currentKey;

    @BeforeEach
    void startResponder() throws Exception {
        ContainerProperties properties = new ContainerProperties(REQUEST_TOPIC);
        properties.setGroupId("it-pp-responder-" + UUID.randomUUID());
        Properties overrides = new Properties();
        overrides.setProperty(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        properties.setKafkaConsumerProperties(overrides);
        properties.setMessageListener((MessageListener<String, String>) record -> {
            if (!record.key().equals(currentKey)) {
                return; // a request from an earlier test
            }
            requestArrivedAtPp.putIfAbsent(record.key(), Instant.now());
            KafkaEnvelope<JsonNode> request = codec.decode(record.value());
            if ("internal.test".equals(request.type())) {
                var bridge = new InternalResponder(codec, sender);
                bridge.handle(record.value(), INTERNAL, data -> data.path("owned").asBoolean()
                        ? bridge.ok(Map.of("quoteId", "owned-quote"))
                        : bridge.error(404, "QUOTE_NOT_FOUND", "Unknown quote"));
                return;
            }
            requestsSeenByPp.add(request);
            if (!answer.test(request)) {
                return;
            }
            Object payload = answerWithError
                    ? ReplyPayload.failed(new ReplyError("VALIDATION_ERROR", "room is not bookable", false))
                    : ReplyPayload.ok(new Quote(request.payload().get("quoteRequestId").asText(), "quote-77"));
            kafkaTemplate.send(REPLY_TOPIC, record.key(), codec.encode(request.reply(QUOTE.replyType(), payload)));
        });
        responder = new KafkaMessageListenerContainer<>(consumerFactory, properties);
        responder.start();
        waitUntil(() -> responder.getAssignedPartitions() != null && !responder.getAssignedPartitions().isEmpty(),
                "responder assignment");
    }

    private static final KafkaOperation INTERNAL = new KafkaOperation("internal", REQUEST_TOPIC,
            "internal.test", REPLY_TOPIC, "internal.test.response");

    @Test
    void internalKafkaRoundTripPreservesOwnershipRefusalAndCorrelatesSuccess() throws Exception {
        replyListener.ready().get(10, TimeUnit.SECONDS);
        currentKey = UUID.randomUUID().toString();
        var calls = InternalCalls.kafka(client);
        var missing = calls.call(INTERNAL, currentKey, Map.of("owned", false));
        assertThat(missing.status()).isEqualTo(404);
        assertThat(missing.body().at("/error/code").asText()).isEqualTo("QUOTE_NOT_FOUND");
        var found = calls.call(INTERNAL, currentKey, Map.of("owned", true));
        assertThat(found.body().path("quoteId").asText()).isEqualTo("owned-quote");
    }

    @AfterEach
    void stopResponder() {
        responder.stop();
    }

    @Test
    void firstRequestFromAFreshInstanceWaitsForItsReplyListener() throws Exception {
        // A new service instance: its own reply group, a listener that is still joining, and a request sent at once.
        ReplyCorrelator freshCorrelator = new ReplyCorrelator(codec);
        ReplyListener freshListener = new ReplyListener(consumerFactory, List.of(REPLY_TOPIC),
                "it-fresh-instance-" + UUID.randomUUID(), freshCorrelator);
        RequestReplyClient freshClient = new RequestReplyClient(sender, freshCorrelator, codec,
                new RetryPolicy(3, Duration.ofSeconds(5)), freshListener.ready(), Duration.ofSeconds(20));
        AtomicReference<Instant> listenerReadyAt = new AtomicReference<>();
        freshListener.ready().thenRun(() -> listenerReadyAt.set(Instant.now()));
        try {
            currentKey = "qr-fresh";
            // A real broker delays the first group join (group.initial.rebalance.delay.ms is 3 s by default, as on
            // Machine 4). Simulate that slow join: the request is made now, the listener joins 1.5 s later. Without
            // the gate PP would answer attempt 1 before the listener reads the topic, and that reply would be lost.
            CompletableFuture<RequestOutcome<Quote>> pending = freshClient.request(QUOTE, "qr-fresh",
                    new QuoteRequest("qr-fresh", "room-9"), Quote.class);
            Thread.sleep(1_500);
            freshListener.start();

            RequestOutcome<Quote> outcome = pending.get(30, TimeUnit.SECONDS);

            assertThat(freshListener.isAssigned()).isTrue();
            assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
            assertThat(outcome.attemptsSent()).as("the first reply must not be lost to the startup race").isEqualTo(1);
            assertThat(requestArrivedAtPp.get("qr-fresh"))
                    .as("PP must receive the first attempt only after the reply listener is positioned")
                    .isAfterOrEqualTo(listenerReadyAt.get());
        } finally {
            freshClient.close();
            freshListener.stop();
        }
    }

    @Test
    void replyIsMatchedToItsRequestByCorrelationId() throws Exception {
        // An unrelated reply on the same topic must not settle this request.
        kafkaTemplate.send(REPLY_TOPIC, "qr-1", codec.encode(KafkaEnvelope.request("x", Map.of())
                .reply(QUOTE.replyType(), ReplyPayload.ok(new Quote("qr-other", "quote-wrong"))))).get();

        currentKey = "qr-1";
        RequestOutcome<Quote> outcome = client.request(QUOTE, "qr-1", new QuoteRequest("qr-1", "room-9"), Quote.class)
                .get(10, TimeUnit.SECONDS);

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(((RequestOutcome.Success<Quote>) outcome).data()).isEqualTo(new Quote("qr-1", "quote-77"));
        assertThat(requestsSeenByPp).isNotEmpty().allSatisfy(request -> {
            assertThat(request.correlationId()).isEqualTo(outcome.correlationId());
            assertThat(request.type()).isEqualTo("booking.quote.request");
        });
    }

    @Test
    void ignoresAnotherOperationsReplyOnTheSameTopicBeforeTheExpectedReply() throws Exception {
        currentKey = "qr-shared";
        answer = request -> {
            // Publish both replies with the same key, so Kafka delivers the wrong type first.
            var wrong = request.reply(KafkaOperations.PP_05_CANCEL_BOOKING.replyType(),
                    ReplyPayload.failed(new ReplyError("NOT_FOUND", "Booking not found", false)));
            kafkaTemplate.send(REPLY_TOPIC, currentKey, codec.encode(wrong));
            return true;
        };

        var outcome = client.request(QUOTE, currentKey, new QuoteRequest(currentKey, "room-9"), Quote.class)
                .get(10, TimeUnit.SECONDS);

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(((RequestOutcome.Success<Quote>) outcome).data()).isEqualTo(new Quote(currentKey, "quote-77"));
    }

    @Test
    void resendsWithTheSameCorrelationIdAndBusinessIdUntilPpReplies() throws Exception {
        answer = request -> request.attempt() == 3;

        currentKey = "qr-2";
        RequestOutcome<Quote> outcome = client.request(QUOTE, "qr-2", new QuoteRequest("qr-2", "room-9"), Quote.class)
                .get(30, TimeUnit.SECONDS);

        assertThat(outcome).isInstanceOf(RequestOutcome.Success.class);
        assertThat(((RequestOutcome.Success<Quote>) outcome).repliedAttempt()).isEqualTo(3);
        assertThat(requestsSeenByPp).extracting(KafkaEnvelope::attempt).startsWith(1, 2, 3);
        assertThat(requestsSeenByPp).extracting(KafkaEnvelope::correlationId).containsOnly(outcome.correlationId());
        assertThat(requestsSeenByPp).extracting(r -> r.payload().get("quoteRequestId").asText()).containsOnly("qr-2");
        assertThat(requestsSeenByPp).extracting(KafkaEnvelope::messageId).doesNotHaveDuplicates();
    }

    @Test
    void timeoutAfterFirstSendAndThreeResendsIsUnknown() throws Exception {
        answer = request -> false;

        currentKey = "qr-3";
        RequestOutcome<Quote> outcome = client.request(QUOTE, "qr-3", new QuoteRequest("qr-3", "room-9"), Quote.class)
                .get(30, TimeUnit.SECONDS);

        assertThat(outcome).isInstanceOf(RequestOutcome.Unknown.class);
        assertThat(outcome.attemptsSent()).isEqualTo(4);
        waitUntil(() -> requestsSeenByPp.size() == 4, "four attempts at PP");
    }

    @Test
    void errorReplyIsReturnedAsADefinitiveError() throws Exception {
        answerWithError = true;

        currentKey = "qr-4";
        RequestOutcome<Quote> outcome = client.request(QUOTE, "qr-4", new QuoteRequest("qr-4", "room-9"), Quote.class)
                .get(10, TimeUnit.SECONDS);

        assertThat(outcome).isInstanceOfSatisfying(RequestOutcome.ErrorReply.class,
                error -> assertThat(error.error().code()).isEqualTo("VALIDATION_ERROR"));
    }

    @Test
    void outboxPublishesACommittedMessageWithItsOriginalMessageId() throws Exception {
        KafkaEnvelope<Map<String, String>> event = KafkaEnvelope.event("booking.outcome.changed", "corr-ob-1",
                Map.of("orderId", "ord-ob-1", "status", "APPROVED"));

        transaction.executeWithoutResult(status -> outbox.enqueue(EVENT_TOPIC, "ord-ob-1", event));

        KafkaEnvelope<JsonNode> received = consumeOne(EVENT_TOPIC, event.messageId());
        assertThat(received.payload().get("orderId").asText()).isEqualTo("ord-ob-1");
        waitUntil(() -> jdbc.queryForObject("SELECT published_at IS NOT NULL FROM outbox_event WHERE message_id = ?",
                Boolean.class, event.messageId()), "row marked published");
    }

    @Test
    void outboxDropsTheMessageWhenTheBusinessTransactionRollsBack() {
        KafkaEnvelope<Map<String, String>> event = KafkaEnvelope.event("booking.outcome.changed", "corr-ob-2",
                Map.of("orderId", "ord-ob-2"));

        transaction.executeWithoutResult(status -> {
            outbox.enqueue(EVENT_TOPIC, "ord-ob-2", event);
            status.setRollbackOnly();
        });

        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox_event WHERE message_id = ?", Integer.class,
                event.messageId())).isZero();
    }

    @Test
    void outboxRefusesAWriteOutsideATransaction() {
        assertThatThrownBy(() -> outbox.enqueue(EVENT_TOPIC, "ord-ob-3",
                KafkaEnvelope.event("booking.outcome.changed", "c", Map.of())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aRowTheBrokerRefusesBlocksOnlyItsOwnKey() throws Exception {
        KafkaEnvelope<Map<String, String>> refused = KafkaEnvelope.event("booking.outcome.changed", "c-a1",
                Map.of("orderId", "ord-a"));
        KafkaEnvelope<Map<String, String>> sameKeyLater = KafkaEnvelope.event("booking.outcome.changed", "c-a2",
                Map.of("orderId", "ord-a"));
        KafkaEnvelope<Map<String, String>> otherKey = KafkaEnvelope.event("booking.outcome.changed", "c-b1",
                Map.of("orderId", "ord-b"));

        transaction.executeWithoutResult(status -> {
            outbox.enqueue("not a valid topic!", "ord-a", refused);
            outbox.enqueue(EVENT_TOPIC, "ord-a", sameKeyLater);
            outbox.enqueue(EVENT_TOPIC, "ord-b", otherKey);
        });

        assertThat(consumeOne(EVENT_TOPIC, otherKey.messageId()).payload().get("orderId").asText()).isEqualTo("ord-b");
        waitUntil(() -> jdbc.queryForObject("SELECT last_error IS NOT NULL AND next_attempt_at > now() "
                + "FROM outbox_event WHERE message_id = ?", Boolean.class, refused.messageId()), "refused row backoff");
        assertThat(jdbc.queryForObject("SELECT published_at IS NULL FROM outbox_event WHERE message_id = ?",
                Boolean.class, sameKeyLater.messageId())).as("must not overtake the earlier row of its key").isTrue();
    }

    @Test
    void onlyOneRelayPublishesAtATime() throws Exception {
        KafkaEnvelope<Map<String, String>> event = KafkaEnvelope.event("booking.outcome.changed", "c-lock",
                Map.of("orderId", "ord-lock"));
        try (Connection otherInstance = dataSource.getConnection()) {
            otherInstance.setAutoCommit(false);
            try (var statement = otherInstance.createStatement()) {
                statement.execute(OutboxRelay.RELAY_LOCK);
            }
            transaction.executeWithoutResult(status -> outbox.enqueue(EVENT_TOPIC, "ord-lock", event));

            assertThat(relay.publishPending()).isZero();
            Thread.sleep(500); // the scheduled relay is also locked out
            assertThat(jdbc.queryForObject("SELECT published_at IS NULL FROM outbox_event WHERE message_id = ?",
                    Boolean.class, event.messageId())).isTrue();
            otherInstance.rollback(); // releases the transaction-scoped lock
        }
        assertThat(consumeOne(EVENT_TOPIC, event.messageId())).isNotNull();
    }

    @Test
    void libraryKeepsItsOwnFlywayHistory() {
        assertThat(jdbc.queryForList("SELECT version FROM flyway_schema_history_cp_messaging WHERE success "
                + "ORDER BY installed_rank", String.class)).contains("1");
    }

    @Test
    void inboxRunsTheHandlerOncePerMessageId() {
        KafkaEnvelope<Map<String, String>> message = KafkaEnvelope.event("booking.outcome.changed", "corr-in-1",
                Map.of("orderId", "ord-in-1"));
        AtomicInteger handled = new AtomicInteger();

        boolean first = inbox.processOnce("booking-service.cp-01", message, handled::incrementAndGet);
        boolean redelivered = inbox.processOnce("booking-service.cp-01", message, handled::incrementAndGet);
        boolean otherConsumer = inbox.processOnce("notification-service.cp-01", message, handled::incrementAndGet);

        assertThat(first).isTrue();
        assertThat(redelivered).isFalse();
        assertThat(otherConsumer).isTrue();
        assertThat(handled).hasValue(2);
    }

    @Test
    void inboxForgetsAMessageWhoseHandlerFailed() {
        KafkaEnvelope<Map<String, String>> message = KafkaEnvelope.event("booking.outcome.changed", "corr-in-2",
                Map.of("orderId", "ord-in-2"));

        assertThatThrownBy(() -> inbox.processOnce("booking-service.cp-01", message, () -> {
            throw new IllegalStateException("database write failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(inbox.processOnce("booking-service.cp-01", message, () -> { })).isTrue();
    }

    private KafkaEnvelope<JsonNode> consumeOne(String topic, String messageId) {
        try (KafkaConsumer<String, String> consumer = new KafkaConsumer<>(Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "it-reader-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest"), new StringDeserializer(),
                new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            Instant deadline = Instant.now().plusSeconds(20);
            List<String> seen = new ArrayList<>();
            while (Instant.now().isBefore(deadline)) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    KafkaEnvelope<JsonNode> envelope = codec.decode(record.value());
                    seen.add(envelope.messageId());
                    if (envelope.messageId().equals(messageId)) {
                        return envelope;
                    }
                }
            }
            throw new AssertionError("message " + messageId + " not published to " + topic + "; saw " + seen);
        }
    }

    private static void waitUntil(java.util.function.BooleanSupplier condition, String what) {
        Instant deadline = Instant.now().plusSeconds(30);
        while (!condition.getAsBoolean()) {
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("timed out waiting for " + what);
            }
            try {
                Thread.sleep(100);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
