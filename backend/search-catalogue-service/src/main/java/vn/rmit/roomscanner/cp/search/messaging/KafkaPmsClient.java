package vn.rmit.roomscanner.cp.search.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.Producer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;

/** Machine 5 uses a separate broker, trust root and envelope from the Machine 4 PP client. */
@Component
@ConditionalOnProperty(name = "cp.pms.client-file")
public class KafkaPmsClient implements PmsClient {
    private static final Logger LOG = LoggerFactory.getLogger(KafkaPmsClient.class);
    private static final String PREFIX = "rs.pms.in.platform-14.";
    // PMS §4.4 allows two resends, one fewer than the default Machine 4 policy.
    private static final RetryPolicy POLICY = new RetryPolicy(2, Duration.ofSeconds(5));
    private final Path file;
    private final ObjectMapper mapper;
    private final Duration callTimeout;
    private final Executor afterReplyTimeout;
    private final ArrayBlockingQueue<Call> outbound = new ArrayBlockingQueue<>(256);
    private final Map<String, Call> pending = new ConcurrentHashMap<>();
    private final CountDownLatch assigned = new CountDownLatch(1);
    private volatile boolean stopped;

    private static final class Call {
        final String id = UUID.randomUUID().toString();
        final String operation;
        final Map<String, Object> payload;
        final CompletableFuture<JsonNode> result = new CompletableFuture<>();
        int issued; // Only the Kafka listener sends requests and matches replies.

        Call(String operation, Map<String, Object> payload) {
            this.operation = operation;
            this.payload = Map.copyOf(payload);
        }
    }

    @Autowired
    public KafkaPmsClient(@Value("${cp.pms.client-file}") Path file, ObjectMapper mapper) {
        this(file, mapper, POLICY.replyTimeout().multipliedBy(POLICY.maxAttempts()),
                CompletableFuture.delayedExecutor(POLICY.replyTimeout().toMillis(), TimeUnit.MILLISECONDS));
    }

    KafkaPmsClient(Path file, ObjectMapper mapper, Duration callTimeout, Executor afterReplyTimeout) {
        this.file = file.toAbsolutePath();
        this.mapper = mapper;
        this.callTimeout = callTimeout;
        this.afterReplyTimeout = afterReplyTimeout;
    }

    @PostConstruct
    public void start() {
        Thread.ofPlatform().daemon().name("pms-search").start(this::listen);
    }

    @PreDestroy
    public void close() {
        stopped = true;
        pending.values().forEach(call -> call.result.cancel(false));
    }

    public boolean awaitAssignment(Duration timeout) throws InterruptedException {
        return assigned.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public CompletableFuture<JsonNode> request(String operation, Map<String, Object> payload) {
        var call = new Call(operation, payload);
        pending.put(call.id, call);
        call.result.whenComplete((reply, error) -> pending.remove(call.id, call));
        // One deadline includes time spent waiting for broker assignment or reconnects.
        call.result.orTimeout(callTimeout.toMillis(), TimeUnit.MILLISECONDS);
        enqueue(call);
        return call.result;
    }

    private void enqueue(Call call) {
        if (stopped) call.result.cancel(false);
        else if (!call.result.isDone() && !outbound.offer(call)) {
            call.result.completeExceptionally(new IllegalStateException("PMS busy"));
        }
    }

    private Properties settings() throws IOException {
        Properties props = new Properties();
        try (InputStream in = Files.newInputStream(file)) {
            props.load(in);
        }
        String ca = props.getProperty("ssl.truststore.location");
        if (ca == null || !"SASL_SSL".equals(props.getProperty("security.protocol"))
                || !"SCRAM-SHA-512".equals(props.getProperty("sasl.mechanism"))) {
            throw new IllegalArgumentException("Invalid PMS client settings");
        }
        props.setProperty("ssl.truststore.location", file.resolveSibling(ca).normalize().toString());
        props.setProperty("ssl.endpoint.identification.algorithm", "HTTPS");
        props.setProperty("enable.auto.commit", "false");
        props.setProperty("max.block.ms", "3000");
        props.setProperty("default.api.timeout.ms", "15000");
        return props;
    }

    private void listen() {
        while (!stopped) {
            try {
                runSession(settings());
            } catch (RuntimeException | IOException ex) {
                if (stopped || Thread.currentThread().isInterrupted()) return;
                // Never log the client settings, JAAS string or partner payload.
                LOG.warn("PMS connection unavailable ({})", ex.getClass().getSimpleName());
                try {
                    Thread.sleep(2000);
                } catch (InterruptedException stopped) {
                    return;
                }
            }
        }
    }

    private void runSession(Properties props) {
        try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
             var producer = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
            // Each replica reads every reply. Sharing a group could send a reply to the wrong CP instance.
            var partitions = consumer.partitionsFor(PREFIX + "response").stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            consumer.assign(partitions);
            consumer.endOffsets(partitions).forEach(consumer::seek);
            assigned.countDown();
            while (!stopped) {
                sendQueued(producer);
                consumer.poll(Duration.ofMillis(50)).forEach(record -> accept(record.key(), record.value()));
            }
        }
    }

    void sendQueued(Producer<String, String> producer) {
        for (int i = 0; i < 32; i++) {
            Call call = outbound.poll();
            if (call == null) break;
            if (call.result.isDone()) continue;
            int attempt = ++call.issued;
            var envelope = Map.of("type", call.operation + ".request", "contractVersion", "1.0",
                    "sourcePlatformId", "platform-14", "timestamp", Instant.now().toString(),
                    "correlationId", call.id, "messageId", UUID.randomUUID().toString(),
                    "attempt", attempt, "payload", call.payload);
            // Only the timer queues a resend. A failed acknowledgement and a lost reply
            // for the same attempt must never schedule two different retries.
            if (POLICY.canResend(attempt)) afterReplyTimeout.execute(() -> enqueue(call));
            try {
                producer.send(new ProducerRecord<>(PREFIX + "request", call.id, mapper.writeValueAsString(envelope)),
                        (metadata, error) -> {
                            if (error != null && !(error instanceof RetriableException)) {
                                call.result.completeExceptionally(error);
                            }
                        });
            } catch (RetriableException ignored) {
                // The timer also covers synchronous failures such as a metadata timeout.
            } catch (IOException | RuntimeException error) {
                call.result.completeExceptionally(error);
            }
        }
    }

    void accept(String key, String value) {
        Call call = key == null ? null : pending.get(key);
        if (call == null || value == null) return;
        try {
            JsonNode msg = mapper.readTree(value);
            JsonNode attempt = msg.path("attempt");
            if (key.equals(msg.path("correlationId").textValue())
                    && "pms".equals(msg.path("sourcePlatformId").textValue())
                    && "1.0".equals(msg.path("contractVersion").textValue())
                    && (call.operation + ".response").equals(msg.path("type").textValue())
                    && attempt.isInt() && attempt.intValue() >= 1 && attempt.intValue() <= call.issued) {
                JsonNode payload = msg.path("payload");
                if (definitive(payload)) call.result.complete(payload);
            }
        } catch (IOException ignored) {
            // A malformed record cannot complete a pending call.
        }
    }

    private static boolean definitive(JsonNode payload) {
        if (!payload.hasNonNull("error")) return payload.path("data").isObject();
        JsonNode error = payload.path("error");
        return !payload.hasNonNull("data") && error.path("code").isTextual()
                && error.path("retryable").isBoolean() && !error.path("retryable").booleanValue();
    }
}
