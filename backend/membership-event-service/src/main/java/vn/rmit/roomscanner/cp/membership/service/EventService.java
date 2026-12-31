package vn.rmit.roomscanner.cp.membership.service;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.dto.Events.EventView;
import vn.rmit.roomscanner.cp.membership.dto.Events.FavouriteView;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;

/* Regional events and favourites. Every method first checks that the customer is Premium right now, so a Standard
 * or expired customer never receives event content (CP-EVENT-S01, CP-EVENT-M01).
 */
@Service
public class EventService {
    private final EventRepository events;
    private final FavouriteRepository favourites;
    private final MembershipRepository memberships;
    private final SuggestionService suggestions;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public EventService(EventRepository events, FavouriteRepository favourites, MembershipRepository memberships,
                        SuggestionService suggestions, TransactionTemplate transaction, Clock clock) {
        this.events = events;
        this.favourites = favourites;
        this.memberships = memberships;
        this.suggestions = suggestions;
        this.transaction = transaction;
        this.clock = clock;
    }

    // HTTP-11: ongoing and upcoming events, soonest first.
    public List<EventView> list(UUID customerId) {
        Instant now = requirePremium(customerId);
        return events.findOpen(customerId, now).stream().map(row -> EventView.of(row.event(), row.favourite()))
                .toList();
    }

    public EventView get(UUID customerId, UUID eventId) {
        requirePremium(customerId);
        return EventView.of(find(eventId), favourites.findActive(customerId, eventId).isPresent());
    }

    // HTTP-13. The suggestions are due at the two-month milestone, or now when it has passed (CP-EVENT-U03).
    public FavouriteView favourite(UUID customerId, UUID eventId) {
        Instant now = requirePremium(customerId);
        RegionalEvent event = find(eventId);
        if (event.hasEndedAt(now)) {
            throw new MembershipException(HttpStatus.CONFLICT, "EVENT_ENDED", "This event has already ended.");
        }
        Instant due = event.suggestionsDueAt();
        UUID favourite = favourites.save(customerId, eventId, due.isAfter(now) ? due : now)
                .orElseThrow(MembershipException::eventNotFound);
        return new FavouriteView(favourite, eventId, true, "QUEUED");
    }

    // Removing a favourite that does not exist changes nothing. A queued PP-07a request is dropped with it.
    public void unfavourite(UUID customerId, UUID eventId) {
        Instant now = requirePremium(customerId);
        transaction.executeWithoutResult(status ->
                favourites.findActive(customerId, eventId).ifPresent(favourite -> {
                    favourites.remove(customerId, eventId, now);
                    suggestions.cancel(favourite, "FAVOURITE_REMOVED", now);
                }));
    }

    private Instant requirePremium(UUID customerId) {
        Instant now = clock.instant();
        if (memberships.findEffective(customerId, now).isEmpty()) {
            throw MembershipException.premiumRequired();
        }
        return now;
    }

    private RegionalEvent find(UUID eventId) {
        return events.find(eventId).orElseThrow(MembershipException::eventNotFound);
    }
}
