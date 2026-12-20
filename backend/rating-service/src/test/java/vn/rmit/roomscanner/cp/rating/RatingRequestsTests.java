package vn.rmit.roomscanner.cp.rating;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static vn.rmit.roomscanner.cp.messaging.KafkaOperations.CP_02_RATING_STATS;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.KafkaEnvelope;
import vn.rmit.roomscanner.cp.messaging.requestreply.EnvelopeSender;
import vn.rmit.roomscanner.cp.rating.messaging.RatingRequests;
import vn.rmit.roomscanner.cp.rating.repository.RatingCache;
import vn.rmit.roomscanner.cp.rating.repository.RatingStatistics;
import vn.rmit.roomscanner.cp.rating.repository.ReviewRepository;
import vn.rmit.roomscanner.cp.rating.repository.ReviewShards;

class RatingRequestsTests {
    private final EnvelopeCodec codec = new EnvelopeCodec();
    private final RatingStatistics stats = mock(RatingStatistics.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final RatingCache cache = new RatingCache(redis, EnvelopeCodec.defaultMapper(), mock(ReviewShards.class));
    private KafkaEnvelope<?> reply;

    private RatingRequests listener(EnvelopeSender sender) {
        return new RatingRequests(codec, sender, mock(ReviewRepository.class), stats, cache);
    }

    private ConsumerRecord<String, String> request(List<String> metrics) {
        var envelope = KafkaEnvelope.request(CP_02_RATING_STATS.requestType(),
                Map.of("providerId", "hotel", "platformId", "partner", "metrics", metrics));
        return new ConsumerRecord<>(CP_02_RATING_STATS.requestTopic(), 0, 0, "hotel", codec.encode(envelope));
    }

    @Test
    void invalidMetricsDoNotReachTheCacheOrShard() {
        var handler = listener((topic, key, response) -> {
            reply = response;
            return CompletableFuture.completedFuture(null);
        });
        handler.receive(request(List.of("FOOD")));
        assertThat(codec.toTree(reply).at("/payload/error/code").asText()).isEqualTo("VALIDATION_ERROR");
        verifyNoInteractions(stats, redis);
    }

    @Test
    void redisOutageFallsBackToShardAndShardFailureIsRetryable() {
        when(redis.opsForHash()).thenThrow(new DataAccessResourceFailureException("cache offline"));
        when(stats.forProvider("partner", "hotel"))
                .thenReturn(new RatingStatistics.Statistics("hotel", new RatingStatistics.Overall(null, 0), Map.of()))
                .thenThrow(new DataAccessResourceFailureException("private database error"));
        var handler = listener((topic, key, response) -> {
            reply = response;
            return CompletableFuture.completedFuture(null);
        });
        handler.receive(request(List.of("OVERALL")));
        assertThat(codec.toTree(reply).at("/payload/data/overall/average").isNull()).isTrue();
        handler.receive(request(List.of("OVERALL")));
        var failed = codec.toTree(reply).path("payload");
        assertThat(failed.at("/error/code").asText()).isEqualTo("TEMPORARILY_UNAVAILABLE");
        assertThat(failed.at("/error/retryable").asBoolean()).isTrue();
        assertThat(failed.toString()).doesNotContain("private database error");
    }

    @Test
    void failedPublishIsReportedToTheListenerContainer() {
        var handler = listener((topic, key, response) ->
                CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")));
        assertThatThrownBy(() -> handler.receive(request(List.of()))).isInstanceOf(CompletionException.class);
    }
}
