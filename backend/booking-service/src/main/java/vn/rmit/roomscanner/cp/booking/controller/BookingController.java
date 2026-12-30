package vn.rmit.roomscanner.cp.booking.controller;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.CancellationRequest;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.CreateOrder;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Envelope;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.HoldRelease;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Quote;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.QuoteRequest;
import vn.rmit.roomscanner.cp.booking.service.BookingList;
import vn.rmit.roomscanner.cp.booking.service.CancellationService;
import vn.rmit.roomscanner.cp.booking.service.HoldReleaseService;
import vn.rmit.roomscanner.cp.booking.service.OrderService;
import vn.rmit.roomscanner.cp.booking.service.QuoteService;

/** HTTP-18 through HTTP-20, HTTP-22 and the explicit hold release. Requests arrive through the Gateway only. */
@RestController
@RequestMapping("/api/v1")
public class BookingController {

    private final QuoteService quotes;
    private final OrderService orders;
    private final HoldReleaseService releases;
    private final CancellationService cancellations;

    private final BookingList bookings;

    public BookingController(QuoteService quotes, OrderService orders, HoldReleaseService releases,
                             CancellationService cancellations, BookingList bookings) {
        this.bookings = bookings;
        this.quotes = quotes;
        this.orders = orders;
        this.releases = releases;
        this.cancellations = cancellations;
    }

    /** HTTP-18: quote and hold the rooms (PP-08). Waits for PP's reply, at most four attempts of 5 s. */
    @PostMapping("/booking-quotes")
    public CompletableFuture<Envelope<Quote>> quote(@RequestHeader HttpHeaders headers,
                                                    @RequestBody(required = false) QuoteRequest body) {
        return quotes.requestQuote(customer(headers), body).thenApply(Envelope::new);
    }

    /** The customer abandons a held quote before checkout; CP queues PP-10 with {@code CUSTOMER_ABANDONED}. */
    @PostMapping("/booking-quotes/{quoteId}/release")
    public ResponseEntity<Envelope<HoldRelease>> release(@RequestHeader HttpHeaders headers,
                                                         @PathVariable String quoteId) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(new Envelope<>(releases.abandon(customer(headers), quoteId)));
    }

    /** HTTP-19: create the order and start the pay-now checkout. {@code 202} with the provider checkout URL. */
    @PostMapping("/bookings")
    public ResponseEntity<String> create(@RequestHeader HttpHeaders headers,
                                         @RequestBody(required = false) CreateOrder body) {
        OrderService.Reply reply = orders.create(customer(headers), headers.getFirst("Idempotency-Key"), body);
        return ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON).body(reply.body());
    }

    /**
     * HTTP-22: ask PP to cancel an accepted booking ({@code bookingId} is PP's reservation ID). {@code 202} with
     * {@code cancellationStatus: REQUESTED}; PP's decision arrives later (PP-05, CP-01).
     */
    @PostMapping("/bookings/{bookingId}/cancellation")
    public ResponseEntity<String> cancel(@RequestHeader HttpHeaders headers, @PathVariable String bookingId,
                                         @RequestBody(required = false) CancellationRequest body) {
        OrderService.Reply reply = cancellations.request(customer(headers), bookingId,
                headers.getFirst("Idempotency-Key"), body);
        return ResponseEntity.status(reply.status()).contentType(MediaType.APPLICATION_JSON).body(reply.body());
    }

    /** HTTP-20. The customer comes exclusively from the Gateway. */
    @GetMapping("/bookings")
    public Envelope<BookingList.Page> list(@RequestHeader HttpHeaders headers,
                                           @RequestParam(required = false) String cursor,
                                           @RequestParam(defaultValue = "10") String limit) {
        return new Envelope<>(bookings.list(customer(headers), cursor, limit));
    }

    /** The Gateway strips client identity headers and injects the verified JWE claims (M2-18). */
    static UUID customer(HttpHeaders headers) {
        String id = headers.getFirst("X-User-Id");
        if (id == null || id.isBlank()) {
            throw new BookingException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
        if (!"CUSTOMER".equals(headers.getFirst("X-User-Role"))) {
            throw new BookingException(HttpStatus.FORBIDDEN, "FORBIDDEN", "A customer account is required.");
        }
        try {
            return UUID.fromString(id);
        } catch (IllegalArgumentException invalid) {
            throw new BookingException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Sign in to continue.");
        }
    }
}
