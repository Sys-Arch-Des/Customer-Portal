package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.domain.SuggestionRequest;
import vn.rmit.roomscanner.cp.membership.messaging.SuggestionRequests;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository.Outcome;
import vn.rmit.roomscanner.cp.messaging.RetryPolicy;

/* Asks PP for stay suggestions when a favourite is due (CP-EVENT-U01, D13). Without a reply the request is sent again
 * three times, five seconds apart (D1). After that it is sent at a slower pace until PP answers or the event ends.
 */
@Service
public class SuggestionService {
    private static final Logger log = LoggerFactory.getLogger(SuggestionService.class);
    private static final RetryPolicy POLICY = RetryPolicy.DEFAULT;
    private static final int BATCH = 100;

    private final SuggestionRepository suggestions;
    private final EventRepository events;
    private final SuggestionRequests requests;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final Duration slowRetry;

    public SuggestionService(SuggestionRepository suggestions, EventRepository events, SuggestionRequests requests,
                             TransactionTemplate transaction, Clock clock,
                             @Value("${cp.membership.suggestion-retry:15m}") Duration slowRetry) {
        this.suggestions = suggestions;
        this.events = events;
        this.requests = requests;
        this.transaction = transaction;
        this.clock = clock;
        this.slowRetry = slowRetry;
    }

    @Scheduled(initialDelayString = "${cp.membership.suggestion-sweep:2s}",
            fixedDelayString = "${cp.membership.suggestion-sweep:2s}")
    public void sweep() {
        Instant now = clock.instant();
        transaction.executeWithoutResult(status -> suggestions.lockOutdated(now, BATCH).forEach(request -> {
            cancel(request.favoriteId(), "OUTDATED", now);
            suggestions.reschedule(request.favoriteId()); // asked again below or once it is eligible
        }));
        transaction.executeWithoutResult(status -> suggestions.lockDue(now, BATCH).forEach(due ->
                events.find(due.eventId()).ifPresent(event -> ask(due.favoriteId(), event, now))));
        transaction.executeWithoutResult(status -> suggestions.lockUnanswered(now, BATCH).forEach(request ->
                events.find(request.eventId()).ifPresent(event -> askAgain(request, event, now))));
    }

    // Stops a favourite's request, also the sends that Kafka has not received yet. A late reply is then stale.
    // Runs inside the caller's transaction.
    public void cancel(UUID favoriteId, String reason, Instant now) {
        suggestions.closeWaiting(favoriteId, Outcome.SKIPPED, reason, now);
        requests.discardUnsent(favoriteId);
    }

    private void ask(UUID favoriteId, RegionalEvent event, Instant now) {
        UUID correlationId = UUID.randomUUID();
        suggestions.open(correlationId, favoriteId, event.version(), nextAttempt(1, now));
        requests.send(correlationId, favoriteId, event, 1);
        log.info("Asked PP for suggestions for favourite {} (correlationId {})", favoriteId, correlationId);
    }

    private void askAgain(SuggestionRequest request, RegionalEvent event, Instant now) {
        if (event.version() != request.eventVersion()) {
            // PP answers a known correlationId with the old event, so the new details need a new request.
            cancel(request.favoriteId(), "EVENT_CHANGED", now);
            ask(request.favoriteId(), event, now);
            return;
        }
        int attempt = request.attempt() + 1;
        if (attempt > POLICY.maxAttempts()) {
            log.warn("PP has not answered request {} after {} attempts", request.correlationId(), request.attempt());
        }
        suggestions.recordResend(request.correlationId(), nextAttempt(attempt, now));
        requests.send(request.correlationId(), request.favoriteId(), event, attempt);
    }

    private Instant nextAttempt(int attempt, Instant now) {
        return now.plus(POLICY.canResend(attempt) ? POLICY.replyTimeout() : slowRetry);
    }
}
