package vn.rmit.roomscanner.cp.booking.controller;

import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Service-to-service read of a stored PP-08 quote. Payment prices HTTP-28 for a booking from it, so the browser
 * never supplies the amount (contract HTTP-28, D23). Reached through Eureka only; the Gateway has no
 * {@code /internal/**} route.
 */
@RestController
public class InternalQuoteController {
    private final InternalQuoteHandler handler;
    public InternalQuoteController(InternalQuoteHandler handler) {
        this.handler = handler;
    }

    /** {@code 404 QUOTE_NOT_FOUND} for an unknown quote, a quote without a PP price, or another customer's quote. */
    @GetMapping("/internal/v1/booking-quotes/{quoteId}")
    public InternalQuoteHandler.QuoteAmount quote(@PathVariable String quoteId, @RequestParam UUID customerId) {
        return handler.quote(quoteId, customerId);
    }
}
