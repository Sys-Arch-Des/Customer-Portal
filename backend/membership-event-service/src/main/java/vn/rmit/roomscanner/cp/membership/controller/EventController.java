package vn.rmit.roomscanner.cp.membership.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.membership.dto.Events.EventView;
import vn.rmit.roomscanner.cp.membership.dto.Events.FavouriteView;
import vn.rmit.roomscanner.cp.membership.dto.Events.Items;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Envelope;
import vn.rmit.roomscanner.cp.membership.service.EventService;

// HTTP-11 and HTTP-13: regional events for active Premium customers. Others get 403 PREMIUM_REQUIRED.
@RestController
@RequestMapping("/api/v1/events")
public class EventController {

    private final EventService events;

    public EventController(EventService events) {
        this.events = events;
    }

    @GetMapping
    public Envelope<Items<EventView>> list(@RequestHeader HttpHeaders headers) {
        return new Envelope<>(new Items<>(events.list(Caller.customer(headers))));
    }

    @GetMapping("/{eventId}")
    public Envelope<EventView> get(@RequestHeader HttpHeaders headers, @PathVariable("eventId") UUID eventId) {
        return new Envelope<>(events.get(Caller.customer(headers), eventId));
    }

    @PostMapping("/{eventId}/favourite")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Envelope<FavouriteView> favourite(@RequestHeader HttpHeaders headers,
                                             @PathVariable("eventId") UUID eventId) {
        return new Envelope<>(events.favourite(Caller.customer(headers), eventId));
    }

    @DeleteMapping("/{eventId}/favourite")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfavourite(@RequestHeader HttpHeaders headers, @PathVariable("eventId") UUID eventId) {
        events.unfavourite(Caller.customer(headers), eventId);
    }
}