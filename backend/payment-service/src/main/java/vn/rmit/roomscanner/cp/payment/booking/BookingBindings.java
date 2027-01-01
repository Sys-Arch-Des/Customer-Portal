package vn.rmit.roomscanner.cp.payment.booking;

import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import vn.rmit.roomscanner.cp.payment.booking.BookingQuotes.Money;

/**
 * Reads the accepted-booking binding from Booking ({@code GET /internal/v1/booking-orders/{orderId}/binding?bookingId=})
 * for a PP-09 command (M2-40, contract §8.8 R4). Booking builds it from its verified PP-04 or PP-06b outcome.
 */
@Component
public class BookingBindings {

    /** Booking's binding of one accepted booking to its order and winning payment. */
    public record Binding(UUID orderId, String bookingId, UUID customerId, String platformId, String providerId,
                          UUID cpPaymentId, String paymentProvider, Money totalAmount, String reservationStatus,
                          String orderStatus) {
    }

    /** {@code FOUND} carries the binding; {@code NOT_FOUND} (404) and {@code UNAVAILABLE} keep the operation pending. */
    public record Answer(Kind kind, Binding binding) {
        public enum Kind { FOUND, NOT_FOUND, UNAVAILABLE }

        public Optional<Binding> found() {
            return Optional.ofNullable(binding);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(BookingBindings.class);

    private final RestClient booking;

    public BookingBindings(@Qualifier("bookingRestClient") RestClient booking) {
        this.booking = booking;
    }

    public Answer find(UUID orderId, String bookingId) {
        Binding binding;
        try {
            binding = booking.get().uri("/internal/v1/booking-orders/{orderId}/binding?bookingId={bookingId}",
                    orderId, bookingId).retrieve().body(Binding.class);
        } catch (RestClientResponseException response) {
            if (response.getStatusCode().value() == 404) {
                return new Answer(Answer.Kind.NOT_FOUND, null);
            }
            log.warn("Booking binding of order {} answered {}", orderId, response.getStatusCode().value());
            return new Answer(Answer.Kind.UNAVAILABLE, null);
        } catch (RestClientException unreachable) {
            log.warn("Booking binding of order {} not readable: {}", orderId, unreachable.getMessage());
            return new Answer(Answer.Kind.UNAVAILABLE, null);
        }
        if (binding == null || binding.orderId() == null || binding.bookingId() == null
                || binding.platformId() == null || binding.platformId().isBlank()) {
            return new Answer(Answer.Kind.UNAVAILABLE, null);
        }
        return new Answer(Answer.Kind.FOUND, binding);
    }
}
