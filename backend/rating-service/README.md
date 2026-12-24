# Rating core (M2-24)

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
(up to 1,000 whitespace-separated words) and optional `categoryRatings`. Each of
`SERVICE`, `FRIENDLINESS` and `ROOM` may occur once with a score of 1–5 and
zero to two distinct `selectedOptionIds` from HTTP-24 for that score.
Comments accept only JSON strings or null. PATCH preserves omitted fields.
Explicit null clears the comment and an array replaces
all category scores. Booking, provider and customer references are immutable.

## Active reviews for Booking

Booking calls `POST /internal/v1/reviews/active-stays` for HTTP-20. The Gateway
does not expose this route. The request contains the verified customer UUID
and 1–50 candidate stays, for example

```json
{"customerId":"00000000-0000-4000-8000-000000000001","stays":[{"platformId":"platform-14","bookingId":"b-1"}]}
```

The response is an array of matching `{platformId, bookingId}` pairs. Rating
queries only the customer's directory-selected shards and checks the active
view so archived reviews never count. An empty array reports no matches.
A required database outage returns 503. The write path still verifies
eligibility and prevents duplicate active reviews.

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

## Verification and integration boundary

Run `mvn -B -pl rating-service -am verify` from `backend` with JDK 21 and Docker.
`RatingApplicationTests` starts the directory and two independent PostgreSQL containers.
It seeds synthetic stays on the server. The migrations contain no eligible bookings.
Booking publishes CP-01 evidence over Kafka. A missing projection returns retryable
503 `BOOKING_PROJECTION_NOT_READY`. Mismatched or unknown evidence returns retryable
503 `REVIEW_EVIDENCE_UNAVAILABLE`. A verified ineligible or early stay returns
409 `REVIEW_NOT_ELIGIBLE`. The comparison uses the instant of the property's first
stay day, including its UTC offset. The browser cannot supply the date or booking status.
