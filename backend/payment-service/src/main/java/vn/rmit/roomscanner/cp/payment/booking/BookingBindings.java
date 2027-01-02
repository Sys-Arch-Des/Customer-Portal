package vn.rmit.roomscanner.cp.payment.booking;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.springframework.stereotype.Component;

import vn.rmit.roomscanner.cp.messaging.EnvelopeCodec;
import vn.rmit.roomscanner.cp.messaging.InternalCalls;
import vn.rmit.roomscanner.cp.payment.booking.BookingQuotes.Money;

/** CP-only Kafka booking.binding request/reply. */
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



    private final InternalCalls calls;
    private final EnvelopeCodec codec;

    public BookingBindings(InternalCalls calls, EnvelopeCodec codec) {
        this.calls = calls;
        this.codec = codec;
    }

    public Answer find(UUID orderId, String bookingId) {
        Binding binding;
        try {
            binding = calls.call(InternalCalls.BINDING, orderId.toString(), Map.of("orderId", orderId, "bookingId", bookingId))
                    .read(codec, Binding.class);
        } catch (InternalCalls.Refusal e) {
            return new Answer(e.status == 404 ? Answer.Kind.NOT_FOUND : Answer.Kind.UNAVAILABLE, null);
        } catch (RuntimeException unavailable) {
            return new Answer(Answer.Kind.UNAVAILABLE, null);
        }
        if (binding == null || binding.orderId() == null || binding.bookingId() == null
                || binding.platformId() == null || binding.platformId().isBlank()) {
            return new Answer(Answer.Kind.UNAVAILABLE, null);
        }
        return new Answer(Answer.Kind.FOUND, binding);
    }
}
