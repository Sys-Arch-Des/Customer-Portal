package vn.rmit.roomscanner.cp.payment.booking;

import java.time.Instant;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import vn.rmit.roomscanner.cp.payment.domain.PaymentException;

/**
 * Reads a customer's stored PP-08 quote from Booking ({@code GET /internal/v1/booking-quotes/{quoteId}}), so
 * HTTP-28 prices the quote the customer is paying for and never trusts an amount from the browser.
 */
@Component
public class BookingQuotes {

    public record Money(Long amount, String currency) {
    }

    public record QuoteAmount(String quoteId, String holdStatus, Money totalAmount, Instant expiresAt) {

        public boolean heldAt(Instant now) {
            return "HELD".equals(holdStatus) && expiresAt != null && expiresAt.isAfter(now);
        }
    }

    private final RestClient booking;

    public BookingQuotes(@Qualifier("bookingRestClient") RestClient booking) {
        this.booking = booking;
    }

    /**
     * @throws PaymentException {@code 404 QUOTE_NOT_FOUND} for an unknown or foreign quote, {@code 503} when Booking
     *                          gives no usable answer
     */
    public QuoteAmount find(String quoteId, UUID customerId) {
        QuoteAmount quote;
        try {
            quote = booking.get().uri("/internal/v1/booking-quotes/{quoteId}?customerId={customerId}", quoteId,
                    customerId).retrieve().body(QuoteAmount.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().value() == 404) {
                throw new PaymentException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND", "We couldn't find this quote.");
            }
            throw unavailable();
        } catch (RestClientException unreachable) {
            throw unavailable();
        }
        if (quote == null || quote.totalAmount() == null || quote.totalAmount().amount() == null
                || quote.totalAmount().currency() == null) {
            throw unavailable();
        }
        return quote;
    }

    private static PaymentException unavailable() {
        return PaymentException.unavailable("BOOKING_TEMPORARILY_UNAVAILABLE",
                "Payment options are temporarily unavailable. Try again in a moment.");
    }
}
