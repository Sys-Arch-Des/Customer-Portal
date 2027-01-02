package vn.rmit.roomscanner.cp.booking.service;

import static vn.rmit.roomscanner.cp.booking.service.PmsDispatch.ORIGIN;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import vn.rmit.roomscanner.cp.booking.domain.BookingException;
import vn.rmit.roomscanner.cp.booking.domain.OrderStatus;
import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.Bookings.Quote;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.*;
import vn.rmit.roomscanner.cp.booking.repository.CancellationRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository;
import vn.rmit.roomscanner.cp.booking.repository.PaidOrderRepository.PaidOrder;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository;
import vn.rmit.roomscanner.cp.booking.repository.QuoteRepository.QuoteRecord;
import vn.rmit.roomscanner.cp.booking.service.PmsDispatch.Call;

/** Signed PMS §§6.4–6.9. Only the first quote selects the route. Subsequent operations use locked rows. */
@Service
public class PmsBooking {
    private static final org.slf4j.Logger log = org.slf4j.LoggerFactory.getLogger(PmsBooking.class);
    private static final Set<String> ZONES = java.time.ZoneId.getAvailableZoneIds();
    private static final Set<String> PROVIDERS = Set.of("platform-sq1-pp", "platform-sq5-pp");
    private final PmsDispatch dispatch;
    private final QuoteRepository quotes;
    private final PaidOrderRepository orders;
    private final ReservationSnapshots snapshots;
    private final CancellationRepository cancellations;
    private final TransactionTemplate tx;
    private final ObjectMapper json;
    private final JdbcClient db;
    private final boolean enabled;

    public PmsBooking(PmsDispatch dispatch, QuoteRepository quotes, PaidOrderRepository orders,
                      ReservationSnapshots snapshots, CancellationRepository cancellations,
                      TransactionTemplate tx, ObjectMapper json, JdbcClient db,
                      @Value("${cp.pms.client-file:}") String clientFile) {
        this.dispatch = dispatch;
        this.quotes = quotes;
        this.orders = orders;
        this.snapshots = snapshots;
        this.cancellations = cancellations;
        this.tx = tx;
        this.json = json;
        this.db = db;
        enabled = !clientFile.isBlank();
    }

    private ObjectNode scope(UUID customer) {
        return json.createObjectNode().put("originPlatformId", ORIGIN).put("customerId", customer.toString());
    }

    static ObjectNode ref(String platform, String id) {
        return com.fasterxml.jackson.databind.node.JsonNodeFactory.instance.objectNode()
                .put("platformId", platform).put("entityId", id);
    }

    private ObjectNode stay(QuoteRecord q) {
        ObjectNode body = scope(q.customerId()).put("quoteRequestId", q.quoteRequestId().toString())
                .put("checkIn", q.checkIn().toString()).put("checkOut", q.checkOut().toString())
                .put("quantity", q.quantity()).put("adults", q.adults()).put("children", q.children());
        return body.set("room", ref(q.platformCode(), q.roomId()));
    }

    CompletableFuture<Quote> quote(UUID customer, UUID id, String platform, QuoteService.Stay selection) {
        if (!PROVIDERS.contains(platform)) throw BookingException.invalid("platformId", "Unknown room source.");
        if (!enabled) throw unavailable();
        String hash = RequestHash.of("PMS", "platform", platform, "stay", selection.hash());
        tx.executeWithoutResult(status -> {
            quotes.insertIfAbsent(new QuoteRepository.NewQuote(id, customer, hash, platform, selection.roomId(),
                    selection.checkIn(), selection.checkOut(), selection.quantity(), selection.adults(), selection.children()));
            QuoteRecord q = quotes.lock(id).orElseThrow();
            if (!customer.equals(q.customerId()) || !hash.equals(q.requestHash())) {
                throw QuoteService.rejection("IDEMPOTENCY_CONFLICT", null);
            }
            if (q.status() == QuoteStatus.REQUESTED || q.status() == QuoteStatus.UNKNOWN) {
                db.sql("UPDATE booking_quote SET fulfilment_route='SHARED_PMS',status='REQUESTED' WHERE quote_request_id=?")
                        .param(id).update();
                dispatch.enqueue("quote", id, id.toString(), stay(q));
            }
        });
        // Any replica may consume the response. Never hold a database connection during the wait.
        return CompletableFuture.supplyAsync(() -> {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
            do {
                QuoteRecord q = quotes.find(id).orElseThrow();
                if (q.status() == QuoteStatus.UNAVAILABLE) throw refusal(q.errorCode());
                if (q.status() == QuoteStatus.UNKNOWN) throw unavailable();
                if (q.status() != QuoteStatus.REQUESTED) return QuoteService.QuoteViews.of(q);
                try {
                    Thread.sleep(200);
                } catch (InterruptedException ex) {
                    Thread.currentThread().interrupt();
                    break;
                }
            } while (System.nanoTime() < end);
            throw unavailable();
        }, Thread::startVirtualThread);
    }

    private static BookingException unavailable() {
        return BookingException.unavailable("QUOTE_TEMPORARILY_UNAVAILABLE", "Partner unavailable. Try this quote again.");
    }

    static BookingException refusal(String code) {
        if (code != null && code.startsWith("RULE_")) {
            String rule = code.substring(5);
            return new BookingException(HttpStatus.UNPROCESSABLE_ENTITY, "BOOKING_RULE_VIOLATED",
                    "This stay does not meet the property rule " + rule + ".",
                    java.util.List.of(new BookingException.FieldError("ruleCode", rule)));
        }
        return QuoteService.rejection(code, null);
    }

    private String rawQuote(QuoteRecord q) {
        return db.sql("SELECT pms_quote_id FROM booking_quote WHERE quote_request_id=?")
                .param(q.quoteRequestId()).query(String.class).single();
    }

    void release(QuoteRecord q, String reason) {
        ObjectNode body = scope(q.customerId()).put("quoteRequestId", q.quoteRequestId().toString())
                .put("reasonCode", reason);
        body.set("quote", ref(q.platformCode(), rawQuote(q)));
        dispatch.enqueue("release", q.quoteRequestId(), q.quoteRequestId().toString(), body);
        quotes.markStatus(q.quoteRequestId(), QuoteStatus.RELEASE_REQUESTED, null);
    }

    void create(PaidOrder order) {
        QuoteRecord q = quotes.find(order.quoteRequestId()).orElseThrow();
        String pp = order.platformCode();
        ObjectNode body = stay(q).put("orderId", order.orderId().toString())
                .put("cpPaymentId", order.paymentId().toString()).put("paymentProvider", order.paymentProvider())
                .put("paymentStatus", "SUCCEEDED").put("paidAt", order.paidAt().toString())
                .put("captureReference", order.captureReference()).put("merchantReference", order.merchantReference())
                .put("fxQuoteId", order.fxQuoteId()).put("fxRate", order.fxRate() == null ? null : order.fxRate().toPlainString());
        body.set("quote", ref(pp, rawQuote(q)));
        body.set("provider", ref(pp, order.providerId()));
        body.set("branch", ref(pp, order.branchId()));
        body.set("totalAmount", json.valueToTree(new Money(order.totalMinor(), order.currency())));
        body.set("baseAmount", body.get("totalAmount"));
        body.set("gatewayAmount", json.valueToTree(new Money(order.gatewayAmountMinor(), order.gatewayCurrency())));
        dispatch.enqueue("create", order.orderId(), order.orderId().toString(), body);
    }

    void cancel(PaidOrder order, UUID id) {
        String booking = db.sql("SELECT pms_booking_id FROM booking_order WHERE booking_id=?")
                .param(order.orderId()).query(String.class).single();
        ObjectNode data = scope(order.customerId()).put("orderId", order.orderId().toString())
                .put("cancellationId", id.toString());
        data.set("booking", ref(order.platformCode(), booking));
        dispatch.enqueue("cancel", order.orderId(), booking, data);
    }

    private void reconcile(PaidOrder order) {
        if (order.status() == OrderStatus.BOOKING_SUBMISSION_PENDING) {
            orders.move(order.orderId(), order.status(), OrderStatus.RECONCILIATION_REQUIRED, "PMS lookup required", null);
        } else if (order.status() != OrderStatus.RECONCILIATION_REQUIRED) return;
        dispatch.enqueue("lookup", order.orderId(), order.orderId().toString(), scope(order.customerId())
                .put("orderId", order.orderId().toString()).put("sourcePlatformId", order.platformCode()));
    }

    void timeout(Call call) {
        if ("cancel".equals(call.kind()) || "release".equals(call.kind())) {
            // Stop sending after three attempts, but keep the correlation open for a late definitive reply.
            db.sql("UPDATE pms_dispatch SET due_at='infinity' WHERE id=?").param(call.id()).update();
            log.warn("PMS {} needs reconciliation for {}", call.kind(), call.businessId());
            return;
        }
        dispatch.finish(call);
        switch (call.kind()) {
            case "quote" -> quotes.markStatus(call.businessId(), QuoteStatus.UNKNOWN, "NO_REPLY");
            case "create", "lookup" -> {
                PaidOrder order = orders.lock(call.businessId()).orElseThrow();
                reconcile(order);
                if ("lookup".equals(call.kind())) {
                    db.sql("UPDATE pms_dispatch SET due_at=now()+interval '1 minute' WHERE business_id=? AND kind='lookup'")
                            .param(order.orderId()).update();
                }
            }
            default -> throw new IllegalStateException("Unexpected PMS timeout");
        }
    }

    void reply(Call call, JsonNode payload, String messageId) {
        JsonNode data = payload.path("data");
        JsonNode error = payload.path("error");
        if (data.isObject() == error.isObject() || error.path("retryable").asBoolean()) return;
        String code = error.path("code").asText("");
        switch (call.kind()) {
            case "quote" -> {
                QuoteRecord q = quotes.lock(call.businessId()).orElseThrow();
                if (error.isObject()) {
                    if ("BOOKING_RULE_VIOLATED".equals(code)) code = "RULE_" + error.path("ruleCode").asText("UNKNOWN");
                    if (!code.matches("[A-Z_]{1,40}")) return;
                    quotes.markStatus(q.quoteRequestId(), QuoteStatus.UNAVAILABLE, code);
                } else if (!hold(q, data)) return;
            }
            case "release" -> {
                if ("QUOTE_NOT_FOUND".equals(code)) {
                    quotes.markStatus(call.businessId(), QuoteStatus.RELEASED, code);
                } else {
                    String state = data.path("inventoryHoldStatus").asText();
                    if (!call.payload().path("quote").equals(data.path("quote"))
                            || !Set.of("RELEASED","EXPIRED","CONVERTED").contains(state)) return;
                    quotes.markStatus(call.businessId(), QuoteStatus.valueOf(state), null);
                }
            }
            case "cancel" -> {
                PaidOrder order = orders.lock(call.businessId()).orElseThrow();
                if (Set.of("BOOKING_NOT_FOUND", "NOT_BOOKING_OWNER", "BOOKING_NOT_CANCELLABLE").contains(code)) {
                    cancellations.settleOpen(order.orderId(), CancellationRepository.Status.REFUSED, code);
                } else if (call.payload().path("cancellationId").equals(data.path("cancellationId"))
                        && "CANCELLED_BY_CUSTOMER".equals(data.path("booking").path("status").asText())) {
                    if (!apply(order, data.path("booking"), messageId)) return;
                } else return;
            }
            default -> {
                PaidOrder order = orders.lock(call.businessId()).orElseThrow();
                if (!order.shared()) return;
                if (order.status() == OrderStatus.BOOKING_SUBMISSION_PENDING
                        || order.status() == OrderStatus.RECONCILIATION_REQUIRED) {
                    if (error.isObject()) {
                        timeout(call);
                        return;
                    }
                    if (!order.orderId().toString().equals(data.path("orderId").asText())) return;
                    switch (data.path("orderDecision").asText()) {
                        case "ACCEPTED" -> {
                            if (!data.path("error").isNull() || !apply(order, data.path("booking"), messageId)) return;
                        }
                        case "REJECTED" -> {
                            String reason = data.path("error").path("code").asText();
                            if (!data.path("booking").isNull() || data.path("error").path("retryable").asBoolean()
                                    || (!PaidBookingService.REJECTIONS.contains(reason)
                                    && !"ENTITLEMENT_REQUIRED".equals(reason))) return;
                            orders.move(order.orderId(), order.status(), OrderStatus.BOOKING_REJECTED,
                                    "PMS rejected order " + reason, null);
                            if ("CAPTURE_ALREADY_USED".equals(reason)) {
                                log.error("PMS order {} requires manual reconciliation: CAPTURE_ALREADY_USED", order.orderId());
                                db.sql("UPDATE booking_order SET rejection_code=?, reconcile_next_at=NULL WHERE booking_id=?")
                                        .params(reason, order.orderId()).update();
                            } else {
                                orders.startCompensation(order.orderId(), reason, "refund-" + order.orderId() + "-v1");
                            }
                        }
                        case "UNKNOWN" -> {
                            timeout(call);
                            return;
                        }
                        default -> { return; }
                    }
                }
            }
        }
        dispatch.finish(call);
    }

    private boolean hold(QuoteRecord q, JsonNode data) {
        ObjectNode echo = stay(q);
        for (var field : echo.properties()) {
            if (!field.getValue().equals(data.path(field.getKey()))) return false;
        }
        String pp = q.platformCode();
        String quote = entity(data, "quote", pp);
        String provider = entity(data, "provider", pp);
        String branch = entity(data, "branch", pp);
        JsonNode price = data.path("totalAmount");
        if (quote == null || provider == null || branch == null || !price.path("amount").isIntegralNumber()
                || !price.path("amount").canConvertToLong() || price.path("amount").asLong() <= 0
                || !"USD".equals(price.path("currency").asText())
                || !ZONES.contains(data.path("propertyTimeZone").asText())
                || !"HELD".equals(data.path("inventoryHoldStatus").asText())) return false;
        Instant expires = Instant.parse(data.path("expiresAt").asText());
        if (!expires.isAfter(Instant.now()) || expires.isAfter(Instant.now().plusSeconds(600))) return false;
        Money total = new Money(price.path("amount").asLong(), "USD");
        db.sql("UPDATE booking_quote SET pms_quote_id=? WHERE quote_request_id=?")
                .params(quote, q.quoteRequestId()).update();
        quotes.markHeld(q.quoteRequestId(), new QuoteReply("pms-" + q.quoteRequestId(), q.quoteRequestId().toString(),
                pp, provider, branch, q.roomId(), q.checkIn(), q.checkOut(), q.quantity(), q.adults(), q.children(),
                "STANDARD", null, total, new Money(0L, "USD"), total, expires, "HELD", null, null));
        return true;
    }

    static String entity(JsonNode data, String field, String platform) {
        JsonNode ref = data.path(field);
        String id = ref.path("entityId").textValue();
        return platform.equals(ref.path("platformId").textValue()) && id != null && !id.isBlank()
                && id.length() <= 64 ? id : null;
    }

    void outcome(String key, JsonNode data, String messageId) {
        UUID id = ReservationSnapshots.orderIdOf(data.path("orderId").asText());
        if (id == null || !key.equals(data.path("booking").path("entityId").textValue())) return;
        orders.lock(id).filter(PaidOrder::shared).ifPresent(order -> apply(order, data, messageId));
    }

    private boolean apply(PaidOrder order, JsonNode data, String messageId) {
        String pp = order.platformCode();
        String booking = entity(data, "booking", pp);
        String returns = data.path("returnStatus").asText();
        if (!order.shared() || booking == null || order.paymentId() == null
                || !ORIGIN.equals(data.path("originPlatformId").textValue())
                || !order.orderId().toString().equals(data.path("orderId").textValue())
                || !order.customerId().toString().equals(data.path("customerId").textValue())
                || !order.paymentId().toString().equals(data.path("cpPaymentId").textValue())
                || !order.providerId().equals(entity(data,"provider",pp))
                || !order.branchId().equals(entity(data,"branch",pp))
                || !order.roomId().equals(entity(data,"room",pp))
                || !order.checkIn().toString().equals(data.path("checkIn").textValue())
                || !order.checkOut().toString().equals(data.path("checkOut").textValue())
                || !matches(order, data.path("totalAmount"))
                || !ReservationSnapshots.RETURN_STATUSES.contains(returns)
                || !data.path("reservationVersion").isIntegralNumber() || !data.path("reservationVersion").canConvertToLong()
                || !Set.of("ELIGIBLE", "NOT_ELIGIBLE").contains(data.path("reviewEligibilityStatus").asText())
                || !ZONES.contains(data.path("propertyTimeZone").asText())) return false;
        String raw = db.sql("SELECT coalesce(pms_booking_id,'') FROM booking_order WHERE booking_id=?")
                .param(order.orderId()).query(String.class).single();
        if (!raw.isEmpty() && !raw.equals(booking)) return false;
        Snapshot snapshot = new Snapshot("pms-" + order.orderId(), order.orderId().toString(),
                order.customerId().toString(), ORIGIN, order.providerId(), null, order.branchId(), null,
                data.path("reservationVersion").longValue(), data.path("status").asText(), null,
                data.hasNonNull("reviewEligibleFrom") ? Instant.parse(data.path("reviewEligibleFrom").asText()) : null,
                data.path("reviewEligibilityStatus").asText(), data.path("propertyTimeZone").textValue(),
                Instant.parse(data.path("updatedAt").asText()),
                new PaymentMirror(order.paymentProvider(), order.paymentId().toString(), "SUCCEEDED", null, null,
                        null, null, returns, null));
        if (!snapshots.apply(order, snapshot, messageId)) return false;
        // An outcome may win the race with a create, lookup or cancellation response.
        db.sql("""
                DELETE FROM pms_dispatch WHERE business_id=? AND
                (kind IN ('create','lookup') OR (kind='cancel' AND ?='CANCELLED_BY_CUSTOMER'))
                """).params(order.orderId(), snapshot.reservationStatus()).update();
        db.sql("UPDATE booking_order SET pms_booking_id=? WHERE booking_id=?")
                .params(booking, order.orderId()).update();
        return true;
    }

    static boolean matches(PaidOrder order, JsonNode amount) {
        return order.currency().equals(amount.path("currency").textValue()) && amount.path("amount").isIntegralNumber()
                && amount.path("amount").canConvertToLong() && order.totalMinor() == amount.path("amount").longValue();
    }
}
