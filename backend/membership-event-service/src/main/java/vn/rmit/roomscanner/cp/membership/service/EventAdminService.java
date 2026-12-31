package vn.rmit.roomscanner.cp.membership.service;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import vn.rmit.roomscanner.cp.membership.domain.EventCity;
import vn.rmit.roomscanner.cp.membership.domain.MembershipException;
import vn.rmit.roomscanner.cp.membership.domain.MembershipException.FieldProblem;
import vn.rmit.roomscanner.cp.membership.domain.RegionalEvent;
import vn.rmit.roomscanner.cp.membership.dto.Events.AdminEventView;
import vn.rmit.roomscanner.cp.membership.dto.Events.CityView;
import vn.rmit.roomscanner.cp.membership.dto.Events.EventInput;
import vn.rmit.roomscanner.cp.membership.repository.EventRepository;
import vn.rmit.roomscanner.cp.membership.repository.FavouriteRepository;

// Admins create, edit and delete regional events (CP-EVENT-S01).
@Service
public class EventAdminService {
    private final EventRepository events;
    private final FavouriteRepository favourites;
    private final SuggestionService suggestions;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public EventAdminService(EventRepository events, FavouriteRepository favourites,
                             SuggestionService suggestions, TransactionTemplate transaction, Clock clock) {
        this.events = events;
        this.favourites = favourites;
        this.suggestions = suggestions;
        this.transaction = transaction;
        this.clock = clock;
    }

    public List<AdminEventView> list() {
        return events.findAll().stream().map(row -> AdminEventView.of(row.event(), row.favourites())).toList();
    }

    public List<CityView> cities() {
        return events.findCities().stream().map(CityView::of).toList();
    }

    public AdminEventView create(UUID adminId, EventInput input) {
        RegionalEvent event = check(UUID.randomUUID(), input, 1);
        events.insert(event, adminId);
        return AdminEventView.of(event, 0);
    }

    // The schedule of existing favourites stays as it was (CP-EVENT-U03).
    public AdminEventView update(UUID eventId, EventInput changes) {
        return transaction.execute(status -> {
            RegionalEvent current = events.lock(eventId).orElseThrow(MembershipException::eventNotFound);
            RegionalEvent edited = check(eventId, merge(current, changes), current.version());
            events.update(edited);
            return AdminEventView.of(edited, favourites.countActive(eventId));
        });
    }

    // Customers no longer see the event, and its favourites stop with it.
    public void delete(UUID eventId) {
        transaction.executeWithoutResult(status -> {
            if (!events.cancel(eventId)) {
                throw MembershipException.eventNotFound();
            }
            Instant now = clock.instant();
            List<UUID> stopped = favourites.findAllActive(eventId);
            favourites.removeAll(eventId, now);
            stopped.forEach(favourite -> suggestions.cancel(favourite, "EVENT_DELETED", now));
        });
    }

    private static EventInput merge(RegionalEvent current, EventInput changes) {
        return new EventInput(
                changes.name() == null ? current.name() : changes.name(),
                changes.description() == null ? current.description() : changes.description(),
                changes.city() == null ? current.city().code() : changes.city(),
                changes.province() == null ? current.province() : changes.province(),
                changes.venue() == null ? current.venue() : changes.venue(),
                changes.startDate() == null ? current.startDate() : changes.startDate(),
                changes.endDate() == null ? current.endDate() : changes.endDate());
    }

    // Reports every invalid field at once, so the form can show them together.
    private RegionalEvent check(UUID eventId, EventInput input, long version) {
        List<FieldProblem> problems = new ArrayList<>();
        String name = required(problems, "name", input.name(), 150, "Enter the event name.");
        String description = required(problems, "description", input.description(), 2000, "Enter a description.");
        String venue = required(problems, "venue", input.venue(), 200, "Enter the location or address.");
        String province = text(problems, "province", input.province(), 100);
        EventCity city = city(problems, input.city());
        LocalDate start = input.startDate();
        LocalDate end = input.endDate();
        if (start == null) {
            problems.add(new FieldProblem("startDate", "Enter the start date."));
        }
        if (end == null) {
            problems.add(new FieldProblem("endDate", "Enter the end date."));
        }
        if (start != null && end != null && end.isBefore(start)) {
            problems.add(new FieldProblem("endDate", "End date must not be before start date."));
        }
        if (!problems.isEmpty()) {
            throw MembershipException.invalid(problems);
        }
        return new RegionalEvent(eventId, name, description, city, province, venue, start, end, version);
    }

    private EventCity city(List<FieldProblem> problems, String code) {
        EventCity city = code == null ? null : events.findCity(code.strip()).orElse(null);
        if (city == null) {
            problems.add(new FieldProblem("city", "Choose a city from the list."));
        }
        return city;
    }

    private static String required(List<FieldProblem> problems, String field, String value, int max, String message) {
        String text = text(problems, field, value, max);
        if (text == null) {
            problems.add(new FieldProblem(field, message));
        }
        return text;
    }

    // The trimmed text, or null when it is missing or blank.
    private static String text(List<FieldProblem> problems, String field, String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String text = value.strip();
        if (text.length() > max) {
            problems.add(new FieldProblem(field, "Use at most " + max + " characters."));
        }
        return text;
    }
}
