# Rating core and provider queries (M2-24, M2-33)

The gateway forwards HTTP-23–27 to Rating on port 8003. Only the two public GET routes
allow guests. Rating trusts the gateway's verified `X-User-Id` and `X-User-Role` headers
on the internal network. Keep port 8003 private.

| Route under `/api/v1` | Behaviour |
| --- | --- |
| GET `/providers/{providerId}/reviews` | Active public reviews with the anonymous display name Guest |
| GET `/review-options?category=SERVICE&stars=4` | Stable option IDs and labels for the selected category and star group |
| POST `/providers/{providerId}/reviews` | One active review per eligible booking, 201 on success |
| GET `/reviews/me` | Active reviews for the caller, including provider names and scores |
| PATCH / DELETE `/reviews/{reviewId}` | Owner-only partial update or archive. DELETE returns 204 on archive or locator repair. Hidden or already reconciled IDs return 404. |

Both provider routes accept an optional `platformId` query parameter. The default
`platform-14` matches the catalogue fixtures. A POST must match the verified stay.
Both lists return `data.items` newest first and `data.nextCursor` (null at the end).
Pass the cursor back to the same list. The default limit is 10 and the range is 1–50.
Temporary failures return HTTP 503 with `Retry-After: 10` and `error.retryable=true`.

POST takes `sourceBookingId`, independent integer `overall` (1–5), optional `comment`
and optional `categoryRatings`. Each of
`SERVICE`, `FRIENDLINESS` and `ROOM` may occur once with a score of 1–5 and
zero to two distinct `selectedOptionIds` from HTTP-24 for that score.
HTTP-25 POST and HTTP-27 PATCH accept a JSON string or null for `comment`.
A comment may contain at most 1,000 whitespace-separated words and 20,000
Unicode code points. Exceeding the character limit returns HTTP 422
`VALIDATION_ERROR` before any write, even for a single unbroken word.
PATCH preserves omitted fields.
Explicit null clears the comment and an array replaces
all category scores. Booking, provider and customer references are immutable.

## Active reviews for Booking

Rating publishes `review.created` and `review.archived` to `rs.cp.rating.events`
for Booking (BE-U02, HTTP-20). The Kafka key is the PP booking ID. The CP
envelope carries the review ID as correlationId and the following payload.

```json
{"customerId":"00000000-0000-4000-8000-000000000001","platformId":"platform-14","bookingId":"b-1","reviewId":"rev-1-example","occurredAt":"2026-12-24T08:00:00Z","version":12}
```

Shard V6 queues one creation for each existing active review while holding
a write lock. Inserts and deletes queue events in the same transaction
as the review change. Edits leave the active state unchanged. Each shard
has its own cp-messaging outbox and relay. A failed send retries with the same
message ID. Versions come from a shard sequence, so they increase across
archive and re-create for a stay on its fixed provider shard. Gaps are safe.

Follow the [Booking rollout order](../booking-service/README.md#review-status-for-http-20-be-u02).
For a rebuild beyond Kafka retention, pause review writes and requeue active
rows from both shards into an empty projection before resuming traffic.

## Physical data model

| Database | Relation | Key and purpose |
| --- | --- | --- |
| review_directory | provider_review_shard | (platform_id, provider_id) → shard_id, 1 or 2 |
| review_directory | review_locator | review_id → customer_id, shard_id, platform_id, provider_id. Indexed by (customer_id, shard_id) for My Reviews and by (platform_id, provider_id) for the [provider FK](../../docs/data-model/README.md#rating-foreign-key-and-upgrade). |
| review_directory | feedback_option | option_id → category, star_group, label |
| review_directory | review_eligibility | source_booking_id → verified stay fixture, customer, platform, provider, eligibility instant and version |
| review_shard_1 and review_shard_2 | review_record | review_id → provider, customer, booking, version, overall, comment, category_ratings JSONB and timestamps |
| Both shards | review | View of active rows in review_record |
| Both shards | archived_review | Separate table with the original fields and archived_at |
| Both shards | outbox_event | Pending and published review events with a stable message ID and per-shard sequence number |

Existing routes take precedence. First lookup assigns a missing route using a hash
and a unique directory insert, even with zero reviews. Both instances read the winning
row. Keep routes stable for the lifetime of the provider. Review IDs carry the original
shard for ownership checks and updates. My Reviews reads the caller's distinct
shards from `review_locator`, then merges at most `limit + 1` active rows per
selected shard using `(created_at, review_id)` as the shared keyset. A required
shard failure fails the page. Use the active `review` view for statistics.

DELETE moves the owned row into `archived_review` with one shard-local
`DELETE ... RETURNING` and `INSERT` statement. The original creation and update
times stay intact. The booking can receive another review once archived.
Shard V2 moves pre-existing archives and V3 backfills active locators once.

The directory and shards have separate transactions. Creation records the locator
before committing the shard insert. If commit fails, Rating checks the generated
ID on the shard and removes its locator only when no active row exists. If the
check or cleanup fails, the original failure is returned. A process crash or a
second outage can still require manual reconciliation with writes paused.

Archive commits the locator removal after the shard move succeeds. If the directory
commit fails, the owner's DELETE retry checks the archive, removes the stale locator
and returns 204. A repeat DELETE with no locator and a request from another customer
both return 404. My Reviews removes stale rows on `404 REVIEW_NOT_FOUND`.

## Provider Kafka API (M2-33)

Both Rating instances consume `rs.cp.rating.request` in group `rs.cp.rating` and
publish to `rs.cp.rating.response` using the [CP contract, §1.3 and §9](https://github.com/Sys-Arch-Des/API_CONTRACT_SQUAD7/blob/401e08ae5efdf8f42d06148f769dbce62e9f9d0e/API%20Contract%20customer%20portal.md).
Use the same Kafka broker, directory, shards and Redis on both instances.
The listener echoes the record key, correlation ID and attempt in the reply
and waits for broker acknowledgement before returning. Reads can be retried.
Malformed envelopes and operations with no known response type are logged
without payloads and skipped. Invalid request fields yield `VALIDATION_ERROR`.

| Operation | Request payload example | Reply payload under `data` |
| --- | --- | --- |
| CP-02 · `rating.stats.request` → `rating.stats.response` | `{"platformId":"platform-14","providerId":"p1","metrics":["OVERALL","SERVICE","FRIENDLINESS","ROOM"]}` | Provider ID and requested summaries. Each rating has an independent count and average. A missing rating has count zero and a null average. |
| CP-03 · `review.list.request` → `review.list.response` | `{"platformId":"platform-14","providerId":"p1","limit":10}` | Active public reviews and `nextCursor`. Send that value as `cursor` on the next request. Same Guest mask, comment and newest-first order as HTTP-23. |

### Components and data flow

1. `RatingRequests` validates the operation. Each instance reads the provider's
   revision on the selected shard and accepts only Redis entries with that
   revision. CP-02 selects the requested metrics from one
   aggregate. CP-03 separates pages by limit and cursor.
2. On a miss, Rating loads the data from the provider's shard.
   `RatingStatistics` aggregates the active view of that shard. The denominator
   for each preset is every rating in the same category and star group
   (1–2, 3 or 4–5), including those with no selection. Zero denominators
   yield 0%. Averages and percentages use two decimal places, half up.
   `ReviewRepository` handles CP-03 using the same shard routing.
3. Each hash expires after 60 seconds and holds one aggregate and up to
   64 pages. Create, edit and archive delete the provider hash after the
   shard write. A generation check prevents in-flight reads from filling
   a deleted or replaced hash. A Redis outage falls back to PostgreSQL.
   If the shard is unavailable, CP-02 and CP-03 return a retryable error
   even on a warm cache. Without the shard revision, Rating cannot tell
   whether a missed Redis delete left stale data in the cache.
   The v2 cache namespace isolates old unversioned entries.

`ReviewShards` registers V3 and V4 as Java migrations to backfill review
locators and their provider routes. The next SQL migration, V5, increments
the provider revision in the same transaction as each review write.

### CP-03 reply size

Rating bounds the UTF-8 key and encoded reply to 1 MiB minus 1 KiB for
Kafka framing. A page may contain fewer items than requested. Follow
`nextCursor` until null. When a page exceeds the budget, Rating sends
the longest fitting prefix with the cursor of its last review. If the
first review cannot fit, the correlated reply carries the non-retryable
error `REVIEW_TOO_LARGE`. This guard covers oversized legacy or imported
records. The HTTP write limit keeps new comments within the single-record
budget even after JSON escaping. Comments are never truncated or skipped.

## Verification and integration boundary

Run `mvn -B -pl rating-service -am verify` from `backend` with JDK 21 and Docker.
`RatingApplicationTests` starts a directory, two PostgreSQL shards, Kafka and Redis.
`ratingRepliesUseOneShardEvictCachedPagesAndSurviveFailover` exercises both
operations, temporarily hides a shard view to check cache hits and shard
isolation, denies Redis DEL during archive and checks that a second Rating
instance ignores the stale hash after taking over the request partition.
`multibytePageResumesAfterLastSentReviewAndRejectsOneOversizedItem` checks
the 49+1 split, exact review order and the single-item error over Kafka.
`RatingRequestsTests` covers invalid metrics, dependency outages and publish failures.
Tests seed synthetic stays on the server. The migrations contain no eligible bookings.
Booking publishes CP-01 evidence over Kafka. A missing projection returns retryable
503 `BOOKING_PROJECTION_NOT_READY`. Mismatched or unknown evidence returns retryable
503 `REVIEW_EVIDENCE_UNAVAILABLE`. A verified ineligible or early stay returns
409 `REVIEW_NOT_ELIGIBLE`. The comparison uses the instant of the property's first
stay day, including its UTC offset. The browser cannot supply the date or booking status.
