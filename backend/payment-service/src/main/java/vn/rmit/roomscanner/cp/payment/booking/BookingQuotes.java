package vn.rmit.roomscanner.cp.payment.booking;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.payment.domain.PaymentException;

/** CP-only Kafka booking.quote request/reply. */
@Component
public class BookingQuotes {

    public record Money(Long amount, String currency) {
    }

    public record QuoteAmount(String quoteId, String holdStatus, Money totalAmount, Instant expiresAt) {

        public boolean heldAt(Instant now) {
            return "HELD".equals(holdStatus) && expiresAt != null && expiresAt.isAfter(now);
        }
    }

    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public BookingQuotes(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    /**
     * @throws PaymentException {@code 404 QUOTE_NOT_FOUND} for an unknown or foreign quote, {@code 503} when Booking
     *                          gives no usable answer
     */
    public QuoteAmount find(String quoteId, UUID customerId) {
        QuoteAmount quote;
        try {
            quote = calls.call(InternalCalls.QUOTE, quoteId.toString(), Map.of("quoteId", quoteId, "customerId", customerId))
                    .read(codec, QuoteAmount.class);
        } catch (InternalCalls.Refusal e) {
            if (e.status == 404) throw new PaymentException(HttpStatus.NOT_FOUND, "QUOTE_NOT_FOUND", "We couldn't find this quote.");
            throw unavailable();
        } catch (RuntimeException invalid) {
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
