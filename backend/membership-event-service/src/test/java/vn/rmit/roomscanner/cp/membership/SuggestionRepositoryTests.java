package vn.rmit.roomscanner.cp.membership;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DuplicateKeyException;

import vn.rmit.roomscanner.cp.membership.domain.MembershipPlan;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.domain.SuggestionRequest;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;
import vn.rmit.roomscanner.cp.membership.repository.MembershipRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository;
import vn.rmit.roomscanner.cp.membership.repository.SuggestionRepository.DueFavourite;

// Which favourites are due for PP-07a, and which requests are sent again.
@SpringBootTest(properties = {"eureka.client.enabled=false", "cp.messaging.outbox.relay-enabled=false"})
class SuggestionRepositoryTests extends MembershipTestDatabase {
    // The two-month milestone of the festival.
    private static final Instant DUE = Instant.parse("2027-02-10T17:00:00Z");
    private static final int ALL = 1000;

    @Autowired
    private SuggestionRepository suggestions;

    @Autowired
    private EventRepository events;

    @Autowired
    private FavouriteRepository favourites;

    @Autowired
    private MembershipRepository memberships;

    private final UUID customer = UUID.randomUUID();

    @Test
    void aFavouriteIsDueFromItsMilestoneUntilItIsRequested() {
        premium(DUE.plus(Duration.ofDays(100)));
        UUID favourite = save(event());

        assertThat(due(DUE.minusSeconds(1))).doesNotContain(favourite);
        assertThat(due(DUE)).contains(favourite);

        suggestions.open(UUID.randomUUID(), favourite, 1, DUE.plusSeconds(5));
        assertThat(due(DUE)).doesNotContain(favourite);
    }

    @Test
    void aStandardOrExpiredCustomerIsNotDue() {
        UUID favourite = save(event());
        assertThat(due(DUE)).doesNotContain(favourite);

        premium(DUE); // ends exactly at the milestone
        assertThat(due(DUE)).doesNotContain(favourite);
    }

    @Test
    void removedFavouritesAndClosedEventsAreNotDue() {
        premium(DUE.plus(Duration.ofDays(100)));
        RegionalEvent removed = event();
        RegionalEvent deleted = event();
        RegionalEvent ended = event();
        UUID first = save(removed);
        UUID second = save(deleted);
        UUID third = save(ended);

        favourites.remove(customer, removed.eventId(), DUE);
        events.cancel(deleted.eventId());

        assertThat(due(DUE)).doesNotContain(first, second).contains(third);
        assertThat(due(ended.endsAt().plusSeconds(1))).doesNotContain(third);
    }

    @Test
    void anUnansweredRequestIsSentAgainUnderTheSameCorrelationId() {
        premium(DUE.plus(Duration.ofDays(100)));
        RegionalEvent event = event();
        UUID favourite = save(event);
        UUID correlation = UUID.randomUUID();
        suggestions.open(correlation, favourite, 1, DUE.plusSeconds(5));

        assertThat(unanswered(DUE.plusSeconds(4), favourite)).isEmpty();
        assertThat(unanswered(DUE.plusSeconds(5), favourite))
                .containsExactly(new SuggestionRequest(correlation, favourite, event.eventId(), 1, 1));

        suggestions.recordResend(correlation, DUE.plusSeconds(10));
        assertThat(unanswered(DUE.plusSeconds(5), favourite)).isEmpty();
        assertThat(unanswered(DUE.plusSeconds(10), favourite)).extracting(SuggestionRequest::attempt)
                .containsExactly(2);
    }

    @Test
    void aRemovedFavouriteIsNotSentAgain() {
        premium(DUE.plus(Duration.ofDays(100)));
        RegionalEvent event = event();
        UUID favourite = save(event);
        suggestions.open(UUID.randomUUID(), favourite, 1, DUE);

        favourites.remove(customer, event.eventId(), DUE);

        assertThat(unanswered(DUE, favourite)).isEmpty();
    }

    @Test
    void aFavouriteWaitsForOnlyOneReply() {
        UUID favourite = save(event());
        suggestions.open(UUID.randomUUID(), favourite, 1, DUE);

        assertThatThrownBy(() -> suggestions.open(UUID.randomUUID(), favourite, 1, DUE))
                .isInstanceOf(DuplicateKeyException.class);
    }

    private List<UUID> due(Instant now) {
        return suggestions.lockDue(now, ALL).stream().map(DueFavourite::favoriteId).toList();
    }

    private List<SuggestionRequest> unanswered(Instant now, UUID favourite) {
        return suggestions.lockUnanswered(now, ALL).stream()
                .filter(request -> request.favoriteId().equals(favourite)).toList();
    }

    private UUID save(RegionalEvent event) {
        return favourites.save(customer, event.eventId(), DUE).orElseThrow();
    }

    private RegionalEvent event() {
        RegionalEvent event = new RegionalEvent(UUID.randomUUID(), "Hung Kings' Temple Festival",
                "Annual national festival", events.findCity("viet-tri").orElseThrow(), "Phu Tho", "Hung Temple",
                LocalDate.of(2027, 4, 12), LocalDate.of(2027, 4, 14), 1);
        events.insert(event, UUID.randomUUID());
        return event;
    }

    // One year of Premium that ends at the given time.
    private void premium(Instant end) {
        MembershipPlan plan = memberships.findPlanOnSale(MembershipPlan.PREMIUM_ANNUAL).orElseThrow();
        UUID purchase = UUID.randomUUID();
        memberships.insertPending(purchase, customer, plan);
        memberships.activate(purchase, UUID.randomUUID(), end.minus(Duration.ofDays(365)), end);
    }
}
