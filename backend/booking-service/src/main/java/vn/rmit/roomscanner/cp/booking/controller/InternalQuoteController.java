package vn.rmit.roomscanner.cp.booking.controller;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;

/**
 * Service-to-service read of a stored PP-08 quote. Payment prices HTTP-28 for a booking from it, so the browser
 * never supplies the amount (contract HTTP-28, D23). Reached through Eureka only; the Gateway has no
 * {@code /internal/**} route.
 */
@RestController
public class InternalQuoteController {

    /** The fields Payment needs. {@code holdStatus} is CP's view of PP's hold. */
    public record QuoteAmount(String quoteId, String holdStatus, Money totalAmount, Instant expiresAt) {
    }

    private final QuoteRepository quotes;

    public InternalQuoteController(QuoteRepository quotes) {
        this.quotes = quotes;
    }

    /** {@code 404 QUOTE_NOT_FOUND} for an unknown quote, a quote without a PP price, or another customer's quote. */
    @GetMapping("/internal/v1/booking-quotes/{quoteId}")
    public QuoteAmount quote(@PathVariable String quoteId, @RequestParam UUID customerId) {
        return quotes.findByQuoteId(quoteId)
                .filter(quote -> quote.customerId().equals(customerId) && quote.totalMinor() != null)
                .map(quote -> new QuoteAmount(quote.quoteId(), quote.status().name(),
                        new Money(quote.totalMinor(), quote.currency()), quote.expiresAt()))
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND",
                        "We couldn't find this quote."));
    }
}
