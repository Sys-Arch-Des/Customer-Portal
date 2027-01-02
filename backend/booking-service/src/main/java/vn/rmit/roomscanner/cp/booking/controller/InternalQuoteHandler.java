package vn.rmit.roomscanner.cp.booking.controller;

import java.time.Instant;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Money;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.messaging.InternalResponder;

@Component
public class InternalQuoteHandler {

    /** The fields Payment needs. {@code holdStatus} is CP's view of PP's hold. */
    public record QuoteAmount(String quoteId, String holdStatus, Money totalAmount, Instant expiresAt) {
    }

    private final QuoteRepository quotes;

    private final InternalResponder rpc;

    public InternalQuoteHandler(InternalResponder rpc, QuoteRepository quotes) {
        this.rpc = rpc;
        this.quotes = quotes;
    }

    /** {@code 404 QUOTE_NOT_FOUND} for an unknown quote, a quote without a PP price, or another customer's quote. */
    public QuoteAmount quote(String quoteId, UUID customerId) {
        return quotes.findByQuoteId(quoteId)
                .filter(quote -> quote.customerId().equals(customerId) && quote.totalMinor() != null)
                .map(quote -> new QuoteAmount(quote.quoteId(), quote.status().name(),
                        new Money(quote.totalMinor(), quote.currency()), quote.expiresAt()))
                .orElseThrow(() -> new BookingException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND",
                        "We couldn't find this quote."));
    }

    @KafkaListener(topics = "rs.cp.booking.quote.request", groupId = "rs.cp.booking.internal",
            autoStartup = "${cp.internal.enabled:true}")
    public void onQuote(String raw) {
        rpc.handle(raw, InternalCalls.QUOTE, body -> {
            try {
                return rpc.ok(quote(body.path("quoteId").asText(), UUID.fromString(body.path("customerId").asText())));
            } catch (BookingException e) {
                return rpc.error(e.status().value(), e.code(), e.getMessage());
            }
        });
    }
}
