package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.Optional;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.domain.SuggestionRequest;
import vn.rmit.roomscanner.cp.membership.dto.Suggestions.Provider;
import vn.rmit.roomscanner.cp.membership.dto.Suggestions.Reply;
import vn.rmit.roomscanner.cp.membership.messaging.SuggestionEvents;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository.Outcome;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository.WaitingRequest;
import vn.rmit.roomscanner.cp.messaging.ReplyError;

/* Decides what to do with PP's reply. PP can take a while, so everything that made the favourite due is checked again
 * before the customer hears about it (D13). The caller holds a transaction.
 */
@Service
public class SuggestionReplyService {
    private static final Logger log = LoggerFactory.getLogger(SuggestionReplyService.class);
    private static final int TOP = 2;
    private static final int MAX_REASON = 100;

    private final SuggestionRepository suggestions;
    private final EventRepository events;
    private final MembershipRepository memberships;
    private final SuggestionService requests;
    private final SuggestionEvents notifications;
    private final Clock clock;

    public SuggestionReplyService(SuggestionRepository suggestions, EventRepository events,
                                  MembershipRepository memberships, SuggestionService requests,
                                  SuggestionEvents notifications, Clock clock) {
        this.suggestions = suggestions;
        this.events = events;
        this.memberships = memberships;
        this.requests = requests;
        this.notifications = notifications;
        this.clock = clock;
    }

    public void answered(UUID correlationId, Reply reply) {
        WaitingRequest waiting = suggestions.lockWaiting(correlationId).orElse(null);
        if (waiting == null) {
            log.info("Skipped a stale PP-07a reply (correlationId {})", correlationId);
            return;
        }
        SuggestionRequest request = waiting.request();
        if (!request.favoriteId().equals(reply.favoriteId()) || !request.eventId().equals(reply.eventId())) {
            log.warn("Skipped a PP-07a reply about another favourite or event (correlationId {})", correlationId);
            return;
        }
        Instant now = clock.instant();
        wantedEvent(waiting, now).ifPresent(event -> {
            suggestions.close(correlationId, Outcome.ANSWERED, null, now);
            suggestions.markDelivered(request.favoriteId(), now);
            notifications.ready(request.favoriteId(), waiting.customerId(), event, top(reply.providers()));
        });
    }

    // A retryable error changes nothing: the request is still waiting and will be sent again. A final error counts
    // only while the request is still wanted. PP may have refused an older version of the event.
    public void refused(UUID correlationId, ReplyError error) {
        if (error.retryable()) {
            log.info("PP could not answer request {} yet: {}", correlationId, error.code());
            return;
        }
        Instant now = clock.instant();
        suggestions.lockWaiting(correlationId).ifPresent(waiting -> wantedEvent(waiting, now).ifPresent(event -> {
            log.error("PP refused request {}: {}", correlationId, error.code());
            suggestions.close(correlationId, Outcome.FAILED, reason(error.code()), now);
            suggestions.markFailed(waiting.request().favoriteId());
        }));
    }

    /* The event of a request that still counts. Otherwise the request is skipped, and an edited event or a customer
     * without Premium makes the favourite due again.
     */
    private Optional<RegionalEvent> wantedEvent(WaitingRequest waiting, Instant now) {
        SuggestionRequest request = waiting.request();
        RegionalEvent event = events.find(request.eventId()).orElse(null);
        if (waiting.removed()) {
            skip(request, "FAVOURITE_REMOVED", now);
        } else if (event == null || event.hasEndedAt(now)) {
            skip(request, "EVENT_CLOSED", now);
        } else if (event.version() != request.eventVersion()) {
            skip(request, "EVENT_CHANGED", now);
            suggestions.reschedule(request.favoriteId());
        } else if (memberships.findEffective(waiting.customerId(), now).isEmpty()) {
            skip(request, "PREMIUM_ENDED", now);
            suggestions.reschedule(request.favoriteId()); // due again if the customer buys Premium again
        } else {
            return Optional.of(event);
        }
        return Optional.empty();
    }

    private void skip(SuggestionRequest request, String reason, Instant now) {
        log.info("Skipped the reply to request {}: {}", request.correlationId(), reason);
        requests.cancel(request.favoriteId(), reason, now);
    }

    // PP sorts by rating. There can be fewer than two, or none.
    private static List<Provider> top(List<Provider> providers) {
        if (providers == null) {
            return List.of();
        }
        return providers.stream().filter(provider -> provider != null && provider.hasRequiredFields())
                .limit(TOP).map(Provider::withSafeLogo).toList();
    }

    private static String reason(String code) {
        if (code == null) {
            return "UNKNOWN";
        }
        return code.length() > MAX_REASON ? code.substring(0, MAX_REASON) : code;
    }
}
