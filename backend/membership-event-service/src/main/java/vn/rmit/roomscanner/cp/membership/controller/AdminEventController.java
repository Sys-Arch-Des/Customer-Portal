package vn.rmit.roomscanner.cp.membership.controller;

import java.util.UUID;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.membership.dto.Events.AdminEventView;
import vn.rmit.roomscanner.cp.membership.dto.Events.CityView;
import vn.rmit.roomscanner.cp.membership.dto.Events.EventInput;
import vn.rmit.roomscanner.cp.membership.dto.Events.Items;
import vn.rmit.roomscanner.cp.membership.dto.Memberships.Envelope;
import vn.rmit.roomscanner.cp.membership.service.EventAdminService;

// HTTP-12: admins manage regional events. Every other role gets 403.
@RestController
@RequestMapping("/api/v1/admin/events")
public class AdminEventController {
    private final EventAdminService events;

    public AdminEventController(EventAdminService events) {
        this.events = events;
    }

    @GetMapping
    public Envelope<Items<AdminEventView>> list(@RequestHeader HttpHeaders headers) {
        Caller.admin(headers);
        return new Envelope<>(new Items<>(events.list()));
    }

    // The cities of the event form.
    @GetMapping("/cities")
    public Envelope<Items<CityView>> cities(@RequestHeader HttpHeaders headers) {
        Caller.admin(headers);
        return new Envelope<>(new Items<>(events.cities()));
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Envelope<AdminEventView> create(@RequestHeader HttpHeaders headers, @RequestBody EventInput input) {
        return new Envelope<>(events.create(Caller.admin(headers), input));
    }

    @PatchMapping("/{eventId}")
    public Envelope<AdminEventView> update(@RequestHeader HttpHeaders headers, @PathVariable("eventId") UUID eventId,
                                           @RequestBody EventInput changes) {
        Caller.admin(headers);
        return new Envelope<>(events.update(eventId, changes));
    }

    @DeleteMapping("/{eventId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@RequestHeader HttpHeaders headers, @PathVariable("eventId") UUID eventId) {
        Caller.admin(headers);
        events.delete(eventId);
    }
}
