package vn.rmit.roomscanner.cp.search.messaging;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Machine 5 uses a separate broker, trust root and envelope from the Machine 4 PP client. */
@Component
@ConditionalOnProperty(name = "cp.pms.client-file")
public class KafkaPmsClient implements PmsClient {
    private static final Logger LOG = LoggerFactory.getLogger(KafkaPmsClient.class);
    private static final String PREFIX = "rs.pms.in.platform-14.";
    private static final Duration TIMEOUT = Duration.ofSeconds(5);
    private final Path file;
    private final ObjectMapper mapper;
    private final ArrayBlockingQueue<Call> outbound = new ArrayBlockingQueue<>(256);
    private final Map<String, Call> pending = new ConcurrentHashMap<>();
    private final CountDownLatch assigned = new CountDownLatch(1);
    private volatile boolean stopped;

    private record Call(String id, String operation, Map<String, Object> payload, CompletableFuture<JsonNode> result) {}

    public KafkaPmsClient(@Value("${cp.pms.client-file}") Path file, ObjectMapper mapper) {
        this.file = file.toAbsolutePath();
        this.mapper = mapper;
    }

    @PostConstruct
    public void start() {
        Thread.ofPlatform().daemon().name("pms-search").start(this::listen);
    }

    @PreDestroy
    public void close() {
        stopped = true;
        pending.values().forEach(call -> call.result().cancel(false));
    }

    public boolean awaitAssignment(Duration timeout) throws InterruptedException {
        return assigned.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public CompletableFuture<JsonNode> request(String operation, Map<String, Object> payload) {
        var call = new Call(UUID.randomUUID().toString(), operation, payload, new CompletableFuture<>());
        pending.put(call.id(), call);
        call.result().whenComplete((reply, error) -> pending.remove(call.id()));
        if (!outbound.offer(call)) call.result().completeExceptionally(new IllegalStateException("PMS busy"));
        return call.result().orTimeout(TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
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

    private void runSession(Properties props) throws IOException {
        try (var consumer = new KafkaConsumer<>(props, new StringDeserializer(), new StringDeserializer());
             var producer = new KafkaProducer<>(props, new StringSerializer(), new StringSerializer())) {
            // Each replica reads every reply. Sharing a group could send a reply to the wrong CP instance.
            var partitions = consumer.partitionsFor(PREFIX + "response").stream()
                    .map(p -> new TopicPartition(p.topic(), p.partition())).toList();
            consumer.assign(partitions);
            consumer.endOffsets(partitions).forEach(consumer::seek);
            assigned.countDown();
            while (!stopped) {
                for (int i = 0; i < 32; i++) {
                    Call call = outbound.poll();
                    if (call == null) break;
                    if (call.result().isDone()) continue;
                    var envelope = Map.of("type", call.operation() + ".request", "contractVersion", "1.0",
                            "sourcePlatformId", "platform-14", "timestamp", Instant.now().toString(),
                            "correlationId", call.id(), "messageId", UUID.randomUUID().toString(),
                            "attempt", 1, "payload", call.payload());
                    producer.send(new ProducerRecord<>(PREFIX + "request", call.id(), mapper.writeValueAsString(envelope)),
                            (metadata, error) -> {
                                if (error != null) call.result().completeExceptionally(error);
                            });
                }
                consumer.poll(Duration.ofMillis(50)).forEach(record -> accept(record.key(), record.value()));
            }
        }
    }

    void accept(String key, String value) {
        Call call = key == null ? null : pending.get(key);
        if (call == null || value == null) return;
        try {
            JsonNode msg = mapper.readTree(value);
            if (key.equals(msg.path("correlationId").textValue())
                    && "pms".equals(msg.path("sourcePlatformId").textValue())
                    && "1.0".equals(msg.path("contractVersion").textValue())
                    && (call.operation() + ".response").equals(msg.path("type").textValue())
                    && msg.path("attempt").asInt() == 1) {
                call.result().complete(msg.path("payload"));
            }
        } catch (IOException ignored) {
            // A malformed record cannot complete a pending call.
        }
    }
}
