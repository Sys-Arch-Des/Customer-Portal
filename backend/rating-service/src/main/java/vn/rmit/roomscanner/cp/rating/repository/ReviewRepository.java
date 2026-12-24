package vn.rmit.roomscanner.cp.rating.repository;

import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Stream;

import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.TransactionException;
import org.springframework.transaction.annotation.Transactional;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

import vn.rmit.roomscanner.cp.rating.domain.ReviewException;
import vn.rmit.roomscanner.cp.rating.dto.Reviews.*;
import vn.rmit.roomscanner.cp.rating.repository.ReviewShards.Shard;
import vn.rmit.roomscanner.cp.rating.service.BookingEligibility.Stay;

@Repository
public class ReviewRepository {
    private final ReviewShards shards;
    private final ObjectMapper json;
    private final RatingCache cache;

    public ReviewRepository(ReviewShards shards, ObjectMapper json, RatingCache cache) {
        this.shards = shards;
        this.json = json;
        this.cache = cache;
    }

    private String encode(List<Score> ratings) {
        try {
            return json.writeValueAsString(ratings);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid rating data", ex);
        }
    }

    private List<Score> decode(String value) {
        try {
            return json.readValue(value, new TypeReference<List<Score>>() {});
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Invalid stored ratings", ex);
        }
    }

    private Written written(ResultSet rs, int row) throws SQLException {
        return new Written(rs.getString("review_id"), rs.getString("provider_id"),
                rs.getString("source_booking_id"), rs.getInt("overall"), rs.getTimestamp("created_at").toInstant());
    }

    public Written create(Stay stay, Create input) {
        Shard shard = shards.provider(stay.platformId(), stay.providerId());
        String id = "rev-" + shard.id() + "-" + UUID.randomUUID();
        // Publish the route before the shard commits. A directory failure rolls back the insert.
        try {
            Written result = shard.transaction().execute(status -> {
                Written created = insert(shard, id, stay, input);
                shards.locate(id, stay.customerId(), shard.id(), stay.platformId(), stay.providerId());
                return created;
            });
            cache.evict(stay.platformId(), stay.providerId());
            return result;
        } catch (DataAccessException | TransactionException failure) {
            // A lost commit acknowledgement can also throw. Never remove a committed review's route.
            try {
                boolean active = shard.db().sql("SELECT EXISTS (SELECT 1 FROM review_record WHERE review_id = ?)")
                        .param(id).query(Boolean.class).single();
                if (!active) shards.removeLocator(id, stay.customerId());
                else cache.evict(stay.platformId(), stay.providerId());
            } catch (DataAccessException | TransactionException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
            throw failure;
        }
    }

    private Written insert(Shard shard, String id, Stay stay, Create input) {
        return shard.db().sql("""
                INSERT INTO review_record (review_id, platform_id, provider_id, provider_name, customer_id,
                    source_booking_id, reservation_version, overall, comment, category_ratings)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                ON CONFLICT (platform_id, source_booking_id) DO NOTHING
                RETURNING review_id, provider_id, source_booking_id, overall, created_at
                """).params(id, stay.platformId(), stay.providerId(), stay.providerName(), stay.customerId(),
                        input.sourceBookingId(), stay.reservationVersion(), input.overall(), input.comment(),
                        input.categoryRatings() == null ? "[]" : encode(input.categoryRatings()))
                .query(this::written).optional().orElseThrow(() ->
                        new ReviewException(409, "REVIEW_ALREADY_EXISTS", "This stay already has a review."));
    }

    private record Updated(String platform, Written review) {}
    private record Provider(String platformId, String providerId) {}

    public Written edit(String customer, String id, Patch patch) {
        Updated updated = shards.review(id).db().sql("""
                UPDATE review_record SET overall = COALESCE(?, overall),
                    comment = CASE WHEN ? THEN ? ELSE comment END,
                    category_ratings = COALESCE(CAST(? AS jsonb), category_ratings), updated_at = now()
                WHERE review_id = ? AND customer_id = ?
                RETURNING platform_id, review_id, provider_id, source_booking_id, overall, created_at
                """).params(patch.overall, patch.hasComment(), patch.comment(),
                        patch.categoryRatings == null ? null : encode(patch.categoryRatings), id, customer)
                .query((rs, row) -> new Updated(rs.getString("platform_id"), written(rs, row)))
                .optional().orElseThrow(ReviewException::notFound);
        cache.evict(updated.platform(), updated.review().providerId());
        return updated.review();
    }

    @Transactional
    public void archive(String customer, String id) {
        Shard shard = shards.review(id);
        // The directory deletion stays uncommitted until the shard-local move succeeds.
        boolean hadLocator = shards.removeLocator(id, customer);
        var moved = shard.db().sql("""
                WITH moved AS (
                    DELETE FROM review_record WHERE review_id = ? AND customer_id = ? RETURNING *
                )
                INSERT INTO archived_review (review_id, platform_id, provider_id, provider_name, customer_id,
                    source_booking_id, reservation_version, overall, comment, category_ratings,
                    created_at, updated_at, archived_at)
                SELECT review_id, platform_id, provider_id, provider_name, customer_id, source_booking_id,
                    reservation_version, overall, comment, category_ratings, created_at, updated_at, now()
                FROM moved
                RETURNING platform_id, provider_id
                """).params(id, customer).query(Provider.class).optional();
        if (moved.isEmpty()) {
            // Retry after the archive committed but the directory deletion rolled back.
            // Commit the repair only for the owner. Ordinary repeat deletes still return 404.
            if (hadLocator && shard.db().sql("""
                    SELECT EXISTS (SELECT 1 FROM archived_review WHERE review_id = ? AND customer_id = ?)
                    """).params(id, customer).query(Boolean.class).single()) {
                return;
            }
            throw ReviewException.notFound();
        }
        // The shard move has committed even if committing the directory cleanup subsequently fails.
        cache.evict(moved.get().platformId(), moved.get().providerId());
    }

    /** Read the active view, not the locator alone: an archived review may still have a stale locator. */
    public List<StayKey> activeStays(ReviewLookup lookup) {
        String customer = lookup.customerId().toString();
        List<Object[]> keys = lookup.stays().stream()
                .map(stay -> new Object[]{stay.platformId(), stay.bookingId()}).toList();
        return shards.forCustomer(customer).stream().flatMap(shard -> shard.db().sql("""
                SELECT platform_id, source_booking_id FROM review
                WHERE customer_id = :customer AND (platform_id, source_booking_id) IN (:keys)
                """).param("customer", customer).param("keys", keys)
                .query((rs, row) -> new StayKey(rs.getString(1), rs.getString(2))).list().stream()).toList();
    }

    private record Cursor(Instant created, String id) {
        static Cursor parse(String cursor, int limit) {
            if (limit < 1 || limit > 50) throw ReviewException.invalid();
            if (cursor == null) return null;
            try {
                if (cursor.length() > 160) throw ReviewException.invalid();
                String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = raw.split("/", -1);
                if (parts.length != 2 || !parts[1].matches("rev-[12]-[0-9a-f-]{36}")) throw ReviewException.invalid();
                Instant time = Instant.parse(parts[0]);
                if (time.isBefore(Instant.EPOCH) || time.isAfter(Instant.parse("9999-12-31T23:59:59Z"))) {
                    throw ReviewException.invalid();
                }
                return new Cursor(time, parts[1]);
            } catch (IllegalArgumentException | java.time.DateTimeException ex) {
                throw ReviewException.invalid();
            }
        }

        String token() {
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString((created + "/" + id).getBytes(StandardCharsets.UTF_8));
        }
    }

    public static String cursorAfter(PublicReview review) {
        return new Cursor(review.createdAt(), review.reviewId()).token();
    }

    private record Entry(Cursor key, String provider, String name, int overall, String comment, String ratings) {}

    private List<Entry> read(Shard shard, String customer, String platform, String provider, Cursor after, int limit) {
        boolean own = customer != null;
        String filter = own ? "customer_id = :customer" : "platform_id = :platform AND provider_id = :provider";
        String seek = after == null ? "" : " AND (created_at, review_id) < (:created, :id)";
        String privateColumns = own ? ", provider_id, provider_name, category_ratings" : "";
        var query = shard.db().sql("""
                SELECT review_id, created_at, overall, comment%s
                FROM review WHERE %s%s ORDER BY created_at DESC, review_id DESC LIMIT :count
                """.formatted(privateColumns, filter, seek)).param("count", limit + 1);
        if (own) query.param("customer", customer);
        else query.param("platform", platform).param("provider", provider);
        if (after != null) {
            query.param("created", OffsetDateTime.ofInstant(after.created(), ZoneOffset.UTC)).param("id", after.id());
        }
        return query.query((rs, row) -> new Entry(
                new Cursor(rs.getTimestamp("created_at").toInstant(), rs.getString("review_id")),
                own ? rs.getString("provider_id") : null, own ? rs.getString("provider_name") : null,
                rs.getInt("overall"), rs.getString("comment"), own ? rs.getString("category_ratings") : null)).list();
    }

    private <T> Page<T> page(Stream<Entry> results, int limit, Function<Entry, T> map) {
        var rows = results.limit(limit + 1).toList();
        String next = rows.size() > limit ? rows.get(limit - 1).key().token() : null;
        return new Page<>(rows.stream().limit(limit).map(map).toList(), next);
    }

    public Page<PublicReview> provider(String platform, String provider, String cursor, int limit) {
        Cursor after = Cursor.parse(cursor, limit);
        var entries = read(shards.provider(platform, provider), null, platform, provider, after, limit);
        return page(entries.stream(), limit, e -> new PublicReview(e.key.id(), "Guest", e.overall, e.comment,
                e.key.created()));
    }

    public Page<OwnReview> mine(String customer, String cursor, int limit) {
        Cursor after = Cursor.parse(cursor, limit);
        // Each shard contributes at most limit + 1 candidates. Use the same order as PostgreSQL COLLATE "C".
        var order = Comparator.comparing(Cursor::created).thenComparing(Cursor::id).reversed();
        var entries = shards.forCustomer(customer).stream()
                .flatMap(shard -> read(shard, customer, null, null, after, limit).stream())
                .sorted(Comparator.comparing(Entry::key, order));
        return page(entries, limit, e -> new OwnReview(e.key.id(), e.provider, e.name, e.overall, e.comment,
                e.key.created(), decode(e.ratings)));
    }
}
