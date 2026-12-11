package vn.rmit.roomscanner.cp.messaging;

import java.util.List;

/**
 * CP ↔ PP Kafka operation index, copied from CP contract v0.6 §3. Change it only together with the contract.
 * Services refer to these constants instead of repeating topic and type strings.
 */
public final class KafkaOperations {

    // CP → PP requests. CP sends the request and waits for the reply.
    public static final KafkaOperation PP_01_SEARCH_PROVIDERS = new KafkaOperation("PP-01",
            "rs.pp.search.request", "provider.search.request", "rs.pp.search.response", "provider.search.response");
    public static final KafkaOperation PP_02_LIST_ROOMS = new KafkaOperation("PP-02",
            "rs.pp.rooms.request", "room.list.request", "rs.pp.rooms.response", "room.list.response");
    public static final KafkaOperation PP_03_GET_ROOM = new KafkaOperation("PP-03",
            "rs.pp.rooms.request", "room.get.request", "rs.pp.rooms.response", "room.get.response");
    public static final KafkaOperation PP_08_QUOTE = new KafkaOperation("PP-08",
            "rs.pp.booking.request", "booking.quote.request", "rs.pp.booking.response", "booking.quote.response");
    public static final KafkaOperation PP_10_RELEASE_QUOTE = new KafkaOperation("PP-10",
            "rs.pp.booking.request", "booking.quote.release.request",
            "rs.pp.booking.response", "booking.quote.release.response");
    public static final KafkaOperation PP_04_CREATE_BOOKING = new KafkaOperation("PP-04",
            "rs.pp.booking.request", "booking.create.request", "rs.pp.booking.response", "booking.create.response");
    public static final KafkaOperation PP_05_CANCEL_BOOKING = new KafkaOperation("PP-05",
            "rs.pp.booking.request", "booking.cancel.request", "rs.pp.booking.response", "booking.cancel.response");
    public static final KafkaOperation PP_06A_LIST_BOOKINGS = new KafkaOperation("PP-06a",
            "rs.pp.booking.request", "booking.list.request", "rs.pp.booking.response", "booking.list.response");
    public static final KafkaOperation PP_06B_LOOKUP_ORDER = new KafkaOperation("PP-06b",
            "rs.pp.booking.request", "booking.lookup.request", "rs.pp.booking.response", "booking.lookup.response");
    public static final KafkaOperation PP_07A_EVENT_SUGGESTIONS = new KafkaOperation("PP-07a",
            "rs.cp.event.favorite.request", "event.suggestions.request",
            "rs.cp.event.favorite.response", "event.suggestions.response");

    // PP → CP requests. CP consumes the request and publishes the reply.
    public static final KafkaOperation CP_02_RATING_STATS = new KafkaOperation("CP-02",
            "rs.cp.rating.request", "rating.stats.request", "rs.cp.rating.response", "rating.stats.response");
    public static final KafkaOperation CP_03_REVIEW_LIST = new KafkaOperation("CP-03",
            "rs.cp.rating.request", "review.list.request", "rs.cp.rating.response", "review.list.response");
    public static final KafkaOperation CP_04_MEMBERSHIP = new KafkaOperation("CP-04",
            "rs.cp.customer.request", "membership.get.request", "rs.cp.customer.response", "membership.get.response");
    public static final KafkaOperation PP_09_PAYMENT_OPERATION = new KafkaOperation("PP-09",
            "rs.cp.payment.command.request", "payment.operation.request",
            "rs.pp.payment.command.response", "payment.operation.acknowledged");

    // One-way events: durable processing, no business reply.
    public static final KafkaEvent CP_01_BOOKING_OUTCOME = new KafkaEvent("CP-01",
            "rs.pp.booking.outcome", "booking.outcome.changed");
    public static final KafkaEvent CP_05_PAYMENT_OPERATION_RESULT = new KafkaEvent("CP-05",
            "rs.pp.payment.command.result", "payment.operation.result");

    public static final List<KafkaOperation> REQUEST_REPLY = List.of(
            PP_01_SEARCH_PROVIDERS, PP_02_LIST_ROOMS, PP_03_GET_ROOM, PP_08_QUOTE, PP_10_RELEASE_QUOTE,
            PP_04_CREATE_BOOKING, PP_05_CANCEL_BOOKING, PP_06A_LIST_BOOKINGS, PP_06B_LOOKUP_ORDER,
            PP_07A_EVENT_SUGGESTIONS, CP_02_RATING_STATS, CP_03_REVIEW_LIST, CP_04_MEMBERSHIP, PP_09_PAYMENT_OPERATION);

    public static final List<KafkaEvent> EVENTS = List.of(CP_01_BOOKING_OUTCOME, CP_05_PAYMENT_OPERATION_RESULT);

    private KafkaOperations() {
    }
}
