package vn.rmit.roomscanner.cp.booking.service;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.OrderRepository.Stay;

/** HTTP-20, contract §8.10. Booking owns the reservation snapshot, Rating owns active reviews. */
@Service
public class BookingList {
    private static final Logger log = LoggerFactory.getLogger(BookingList.class);
    // Both M2 property countries (VN and TH) use UTC+7.
    private static final ZoneId DEFAULT_PROPERTY_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    public record Page(List<Item> items, UUID nextCursor) {}
    public record Item(UUID orderId, String bookingId, String orderStatus, String bookingStatus, String platformId,
                       String providerId, String providerName, LocalDate checkIn, LocalDate checkOut,
                       String reservationStatus, String reviewEligibilityStatus, Instant reviewEligibleFrom,
                       String group) {}
    private record StayKey(String platformId, String bookingId) {}
    private record Lookup(UUID customerId, List<StayKey> stays) {}

    private final OrderRepository orders;
    private final RestClient rating;

    public BookingList(OrderRepository orders, RestClient ratingRestClient) {
        this.orders = orders;
        this.rating = ratingRestClient;
    }

    public Page list(UUID customer, String cursor, String limit) {
        int size;
        try {
            size = Integer.parseInt(limit);
            if (size < 1 || size > 50) throw new NumberFormatException();
        } catch (NumberFormatException invalid) {
            throw BookingException.invalid("limit", "Use a page size of 1 to 50.");
        }
        UUID after = null;
        if (cursor != null) {
            try {
                after = UUID.fromString(cursor);
                if (!after.toString().equalsIgnoreCase(cursor)) throw new IllegalArgumentException();
            } catch (IllegalArgumentException invalid) {
                throw BookingException.invalid("cursor", "Use the cursor returned by the previous page.");
            }
        }
        List<Stay> rows = orders.stays(customer, after, size + 1);
        List<Stay> page = rows.subList(0, Math.min(rows.size(), size));
        Instant now = Instant.now();
        List<StayKey> candidates = page.stream().filter(s -> eligible(s, now)).map(BookingList::key).toList();
        Set<StayKey> active = activeReviews(customer, candidates);
        return new Page(page.stream().map(s -> item(s, now, active.contains(key(s)))).toList(),
                rows.size() > size ? page.getLast().orderId() : null);
    }

    private static StayKey key(Stay stay) {
        return new StayKey(stay.platformId(), stay.bookingId());
    }

    private Set<StayKey> activeReviews(UUID customer, List<StayKey> candidates) {
        if (candidates.isEmpty()) return Set.of();
        try {
            StayKey[] reply = rating.post().uri("/internal/v1/reviews/active-stays")
                    .body(new Lookup(customer, candidates)).retrieve().body(StayKey[].class);
            if (reply == null) throw unavailable();
            for (StayKey stay : reply) {
                if (stay == null || !candidates.contains(stay)) throw unavailable();
            }
            return Set.copyOf(List.of(reply));
        } catch (RestClientException | IllegalStateException failure) {
            throw unavailable();
        }
    }

    private static BookingException unavailable() {
        return BookingException.unavailable("SERVICE_UNAVAILABLE", "Could not verify review status. Try again.");
    }

    private static boolean eligible(Stay stay, Instant now) {
        return stay.bookingId() != null && "BOOKING_ACCEPTED".equals(stay.orderStatus())
                && ("APPROVED".equals(stay.reservationStatus()) || "COMPLETED".equals(stay.reservationStatus()))
                && "ELIGIBLE".equals(stay.reviewEligibilityStatus()) && stay.reviewEligibleFrom() != null
                && !now.isBefore(stay.reviewEligibleFrom().toInstant());
    }

    private static ZoneId propertyZone(Stay stay) {
        if (stay.propertyTimeZone() == null) return DEFAULT_PROPERTY_ZONE;
        try {
            return ZoneId.of(stay.propertyTimeZone());
        } catch (DateTimeException invalidZone) {
            log.warn("Invalid property time zone for order {}. Using {}.", stay.orderId(), DEFAULT_PROPERTY_ZONE);
            return DEFAULT_PROPERTY_ZONE;
        }
    }

    static Item item(Stay stay, Instant now, boolean reviewed) {
        boolean accepted = "BOOKING_ACCEPTED".equals(stay.orderStatus());
        String status = accepted ? ReservationSnapshots.customerStatus(stay.reservationStatus()) : "REJECTED";
        String group = "PAST";
        if (eligible(stay, now) && !reviewed) {
            group = "NOT_REVIEWED";
        } else if (accepted && ("PENDING".equals(stay.reservationStatus()) || "APPROVED".equals(stay.reservationStatus()))) {
            if (now.atZone(propertyZone(stay)).toLocalDate().isBefore(stay.checkOut())) group = "PENDING_AND_ACTIVE";
        }
        return new Item(stay.orderId(), stay.bookingId(), stay.orderStatus(), status, stay.platformId(),
                stay.providerId(), stay.providerName(), stay.checkIn(), stay.checkOut(), stay.reservationStatus(),
                stay.reviewEligibilityStatus(), stay.reviewEligibleFrom() == null ? null : stay.reviewEligibleFrom().toInstant(),
                group);
    }
}
