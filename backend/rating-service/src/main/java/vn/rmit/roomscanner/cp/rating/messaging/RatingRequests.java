package vn.rmit.roomscanner.cp.rating.messaging;

import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_02_RATING_STATS;
import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_03_REVIEW_LIST;

import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.databind.JsonNode;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.ReplyError;
import vn.rmit.roomscanner.cp.messaging.ReplyPayload;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.PublicReview;
import vn.rmit.roomscanner.cp.rating.repository.RatingCache;
import vn.rmit.roomscanner.cp.rating.repository.RatingStatistics;
import vn.rmit.roomscanner.cp.rating.repository.RatingStatistics.Metric;
import vn.rmit.roomscanner.cp.rating.repository.RatingStatistics.Statistics;
import vn.rmit.roomscanner.cp.rating.repository.ReviewRepository;

@Component
public class RatingRequests {
    private static final Logger log = LoggerFactory.getLogger(RatingRequests.class);
    private final EnvelopeCodec codec;
    private final EnvelopeSender sender;
    private final ReviewRepository reviews;
    private final RatingStatistics statistics;
    private final RatingCache cache;

    public RatingRequests(EnvelopeCodec codec, EnvelopeSender sender, ReviewRepository reviews,
                          RatingStatistics statistics, RatingCache cache) {
        this.codec = codec;
        this.sender = sender;
        this.reviews = reviews;
        this.statistics = statistics;
        this.cache = cache;
    }

    @KafkaListener(id = "ratingRequests", idIsGroup = false,
            topics = "#{T(vn.rmit.roomscanner.cp.messaging.KafkaOperations).CP_02_RATING_STATS.requestTopic()}")
    public void receive(ConsumerRecord<String, String> record) {
        KafkaEnvelope<JsonNode> request;
        try {
            request = codec.decode(record.value());
        } catch (EnvelopeCodec.InvalidEnvelopeException invalid) {
            log.warn("Ignoring invalid rating envelope at partition {} offset {}", record.partition(), record.offset());
            return;
        }
        boolean stats = CP_02_RATING_STATS.requestType().equals(request.type());
        var operation = stats ? CP_02_RATING_STATS : CP_03_REVIEW_LIST;
        if (!operation.requestType().equals(request.type())) {
            // No contract reply type can be inferred for another operation on this shared topic.
            log.warn("Ignoring unknown rating operation at partition {} offset {}", record.partition(), record.offset());
            return;
        }
        ReplyPayload<?> reply;
        try {
            if (request.attempt() == null) throw ReviewException.invalid();
            reply = ReplyPayload.ok(query(request.payload(), stats));
        } catch (ReviewException invalid) {
            reply = ReplyPayload.failed(new ReplyError(invalid.code, invalid.getMessage(), invalid.status >= 500));
        } catch (RuntimeException failure) {
            log.warn("Rating read failed ({})", failure.getClass().getSimpleName());
            reply = ReplyPayload.failed(new ReplyError("TEMPORARILY_UNAVAILABLE", "Rating is unavailable.", true));
        }
        // A record is acknowledged only after the reply has reached Kafka.
        sender.send(operation.replyTopic(), record.key(), request.reply(operation.replyType(), reply)).join();
    }

    public record ReviewPage(List<PublicReview> items, String nextCursor) {}

    private Object query(JsonNode payload, boolean stats) {
        String platform = id(payload, "platformId");
        String provider = id(payload, "providerId");
        if (stats) {
            var requested = metrics(payload.path("metrics"));
            return cache.read(platform, provider, "stats", Statistics.class,
                    () -> statistics.forProvider(platform, provider)).select(requested);
        }
        JsonNode size = payload.path("limit");
        if (!size.isMissingNode() && (!size.isIntegralNumber() || !size.canConvertToInt())) {
            throw ReviewException.invalid();
        }
        int limit = size.asInt(10);
        JsonNode token = payload.path("cursor");
        if (limit < 1 || limit > 50 || (!token.isMissingNode() && !token.isNull() && !token.isTextual())
                || (token.isTextual() && (token.textValue().isBlank() || token.textValue().length() > 160))) {
            throw ReviewException.invalid();
        }
        String cursor = token.textValue();
        String field = "page:" + limit + ":" + (cursor == null ? "" : cursor);
        return cache.read(platform, provider, field, ReviewPage.class, () -> {
            var page = reviews.provider(platform, provider, cursor, limit);
            return new ReviewPage(page.items(), page.nextCursor());
        });
    }

    private static String id(JsonNode payload, String name) {
        String id = payload.path(name).textValue();
        if (id == null || id.isBlank() || id.length() > 255 || id.indexOf(0) >= 0) throw ReviewException.invalid();
        return id;
    }

    private static List<Metric> metrics(JsonNode values) {
        if (!values.isArray() || values.isEmpty()) throw ReviewException.invalid();
        var requested = new ArrayList<Metric>();
        for (var value : values) {
            try {
                requested.add(Metric.valueOf(value.asText()));
            } catch (IllegalArgumentException invalid) {
                throw ReviewException.invalid();
            }
        }
        return requested;
    }
}
