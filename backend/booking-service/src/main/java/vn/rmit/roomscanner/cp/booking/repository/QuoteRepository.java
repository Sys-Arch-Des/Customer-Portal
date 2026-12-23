package vn.rmit.roomscanner.cp.booking.repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import vn.rmit.roomscanner.cp.booking.domain.QuoteStatus;
import vn.rmit.roomscanner.cp.booking.dto.PartnerPayloads.QuoteReply;

/** {@code booking_quote}: one row per PP-08 quote request. Callers hold a transaction. */
@Repository
public class QuoteRepository {

    public record QuoteRecord(UUID quoteRequestId, UUID customerId, String requestHash, String platformCode,
                              String fulfilmentRoute, String roomId, LocalDate checkIn, LocalDate checkOut,
                              int quantity, int adults, int children, QuoteStatus status, String errorCode,
                              String quoteId, String providerId, String branchId, String membership,
                              String discountPackageId, String currency, Long subtotalMinor, Long discountMinor,
                              Long totalMinor, Instant expiresAt) {
    }

    public record NewQuote(UUID quoteRequestId, UUID customerId, String requestHash, String platformCode,
                           String roomId, LocalDate checkIn, LocalDate checkOut, int quantity, int adults,
                           int children) {
    }

    private static final String COLUMNS = """
            quote_request_id, customer_id, request_hash, platform_code, fulfilment_route, pp_room_id,
            check_in_date, check_out_date, room_quantity, adult_count, child_count, status, error_code,
            pp_quote_id, pp_provider_id, pp_branch_id, membership_tier, pp_discount_package_id, currency,
            subtotal_minor, discount_minor, total_minor, expires_at""";

    private final JdbcClient db;

    public QuoteRepository(JdbcClient db) {
        this.db = db;
    }

    /** Inserts a new request, or does nothing when the ID exists. Returns whether this call inserted it. */
    public boolean insertIfAbsent(NewQuote quote) {
        return db.sql("""
                INSERT INTO booking_quote (quote_request_id, customer_id, request_hash, platform_code, pp_room_id,
                    check_in_date, check_out_date, room_quantity, adult_count, child_count, status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'REQUESTED')
                ON CONFLICT (quote_request_id) DO NOTHING
                """).params(quote.quoteRequestId(), quote.customerId(), quote.requestHash(), quote.platformCode(),
                        quote.roomId(), quote.checkIn(), quote.checkOut(), quote.quantity(), quote.adults(),
                        quote.children())
                .update() == 1;
    }

    public Optional<QuoteRecord> lock(UUID quoteRequestId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_quote WHERE quote_request_id = ? FOR UPDATE")
                .param(quoteRequestId).query(QuoteRepository::map).optional();
    }

    public Optional<QuoteRecord> lockByQuoteId(String quoteId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_quote WHERE pp_quote_id = ? FOR UPDATE")
                .param(quoteId).query(QuoteRepository::map).optional();
    }

    public Optional<QuoteRecord> find(UUID quoteRequestId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_quote WHERE quote_request_id = ?")
                .param(quoteRequestId).query(QuoteRepository::map).optional();
    }

    public Optional<QuoteRecord> findByQuoteId(String quoteId) {
        return db.sql("SELECT " + COLUMNS + " FROM booking_quote WHERE pp_quote_id = ?")
                .param(quoteId).query(QuoteRepository::map).optional();
    }

    /** Whether another quote request already owns this PP quote ID. */
    public boolean quoteIdTakenByOther(String quoteId, UUID quoteRequestId) {
        return db.sql("SELECT count(*) FROM booking_quote WHERE pp_quote_id = ? AND quote_request_id <> ?")
                .params(quoteId, quoteRequestId).query(Integer.class).single() > 0;
    }

    public void markHeld(UUID quoteRequestId, QuoteReply reply) {
        db.sql("""
                UPDATE booking_quote SET status = 'HELD', error_code = NULL, pp_quote_id = ?, pp_provider_id = ?,
                    pp_branch_id = ?, membership_tier = ?, pp_discount_package_id = ?, currency = ?,
                    subtotal_minor = ?, discount_minor = ?, total_minor = ?, expires_at = ?, provider_name = ?,
                    room_name = ?, updated_at = now()
                WHERE quote_request_id = ?
                """).params(reply.quoteId(), reply.providerId(), reply.branchId(), reply.membership(),
                        reply.discountPackageId(), reply.totalAmount().currency(), reply.subtotalAmount().amount(),
                        reply.discountAmount().amount(), reply.totalAmount().amount(),
                        OffsetDateTime.ofInstant(reply.expiresAt(), ZoneOffset.UTC), name(reply.providerName()),
                        name(reply.roomName()), quoteRequestId)
                .update();
    }

    /** D26 names are optional display text: blank becomes null, and an overlong one is cut, never rejected. */
    static String name(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.strip();
        return trimmed.length() > 200 ? trimmed.substring(0, 200) : trimmed;
    }

    public void markStatus(UUID quoteRequestId, QuoteStatus status, String errorCode) {
        db.sql("UPDATE booking_quote SET status = ?, error_code = ?, updated_at = now() WHERE quote_request_id = ?")
                .params(status.name(), errorCode, quoteRequestId).update();
    }

    private static QuoteRecord map(ResultSet rs, int row) throws SQLException {
        OffsetDateTime expires = rs.getObject("expires_at", OffsetDateTime.class);
        return new QuoteRecord(rs.getObject("quote_request_id", UUID.class), rs.getObject("customer_id", UUID.class),
                rs.getString("request_hash"), rs.getString("platform_code"), rs.getString("fulfilment_route"),
                rs.getString("pp_room_id"), rs.getObject("check_in_date", LocalDate.class),
                rs.getObject("check_out_date", LocalDate.class), rs.getInt("room_quantity"),
                rs.getInt("adult_count"), rs.getInt("child_count"), QuoteStatus.valueOf(rs.getString("status")),
                rs.getString("error_code"), rs.getString("pp_quote_id"), rs.getString("pp_provider_id"),
                rs.getString("pp_branch_id"), rs.getString("membership_tier"),
                rs.getString("pp_discount_package_id"), rs.getString("currency"),
                rs.getObject("subtotal_minor", Long.class), rs.getObject("discount_minor", Long.class),
                rs.getObject("total_minor", Long.class), expires == null ? null : expires.toInstant());
    }
}
