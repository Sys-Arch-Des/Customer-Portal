# M2-26 · Customer Portal schema review

[Issue #50](https://github.com/Sys-Arch-Des/Customer-Portal/issues/50) · Integration 1 · TW-S07

Open [RoomScanner-Squad7-M2.drawio](RoomScanner-Squad7-M2.drawio) in diagrams.net. The nine original CP pages describe the **design**. Use **A1–A6** at the end for the physical tables, keys, types and nullability. The source is [Squad 7's CP-fixed model at c000b88](https://github.com/Sys-Arch-Des/Provider-Portal/blob/c000b887f5619d83d3e92c8ada108a1e79f3baee/Documents/diagrams/merged/merged%20(2)%20-%20CP%20fixed.drawio). This copy preserves the shared identifiers and PP pages. The editable composite relationship is on CP · Review directory and A3.

The original comparison covered Customer Portal [main at 0ce4464](https://github.com/Sys-Arch-Des/Customer-Portal/tree/0ce4464/backend) plus the two V4 migrations. The ledger below also records later changes, including the Booking tables still marked as planned on CP · Booking. The six baselines run `SELECT 1` and create no business tables.

## Migration ledger

The ledger covers 22 SQL migrations and two Java migrations, including the M2-32 review events and Booking projection. SQL paths are relative to each backend module's `src/main/resources/db`. The two Java migrations live in [Rating's repository package](../../backend/rating-service/src/main/java/vn/rmit/roomscanner/cp/rating/repository) and run in the shard history. The original physical pages were built from a disposable PostgreSQL 17 catalogue after applying the SQL in separate schemas for each migration history. The 158 column entries cover 20 table definitions and one view, counting shared definitions only once.

| Module | Migration | Comparison and disposition |
| --- | --- | --- |
| Identity | migration/V1__baseline.sql | CP 1 · Directory baseline only. |
| Identity | migration/V2__account_directory.sql | A1 · `account_shard`, `account_directory`, `country`. The implementation uses `shard_status` and `country_name`, adds creation times, enforces unique email, phone and SSO pair, and seeds VN/TH routes. Both shard references are local FKs. `account_migration` stays planned for M2-22. |
| Identity | shard/V1__user_account.sql | A2 · `user_account` and `account_token`. Email is unique on lower(email), phone on (dial code, number). Encrypted passport and token hash are bytea. Only activation tokens exist. Country and directory IDs are logical references. |
| Identity | shard/V2__registration_claim.sql | A2 · Adds `registration_claim` with one registration or cleanup claim per user. A claim can precede its account. |
| Identity | shard/V3__login_session.sql | A2 · `auth_session` replaces the design's refresh_session. Created, rotated and refresh expiry times are stored, while auth method, user agent and IP are absent. `login_failure` adds the indexed failure history. The three account child FKs cascade on deletion. |
| Rating | migration/V1__baseline.sql | CP 7 · Directory baseline only. |
| Rating | migration/V2__review_directory.sql | A3 · `provider_review_shard` uses (platform_id, provider_id) and shard 1 or 2. `feedback_option` is centralized, ordered by ID without display_order or is_active. `review_eligibility` is the temporary source_booking_id projection with eligibility instant, version and provider name. Branch, stay dates, time zone and full booking evidence await #54. |
| Rating | migration/V3__review_locator.sql | A3 · Active IDs only. customer_id and shard_id support My Reviews. No archive flag or creation time is required here. |
| Rating | migration/V4__locator_provider_route.sql | A3 · Adds the provider pair, its index and the local composite FK described below. |
| Rating | shard/V1__reviews.sql | A4 · `review_record` stores independent overall and comment. JSONB category_ratings holds the designed subscores and selected option IDs. Validation counts words without storing a counter. Source booking and customer IDs are external references. |
| Rating | shard/V2__physical_archive.sql | A4 · `review` is the active view. `archived_review` is a separate table preserving original fields and timestamps plus archived_at. DELETE moves the row. One active stay per (platform_id, source_booking_id). Both list indexes order by creation time and ID. |
| Rating | shard/V3__BackfillReviewLocator.java | A3/A4 · Projects legacy active IDs from each shard into the directory. No archive rows or new tables. |
| Rating | shard/V4__BackfillLocatorProviders.java | A3/A4 · Restores provider pairs from the active records on their actual shards. Never infers a provider from a shard number. |
| Rating | shard/V5__provider_review_revision.sql | A4 · Each write to `review_record` increments the provider's shard-local revision in the same transaction. The primary key is (platform_id, provider_id). No row means revision zero. The revision survives archival of the last active review. |
| Rating | shard/V6__review_events.sql | A4 · On each shard, inserts and deletes on `review_record` queue `review.created` and `review.archived` in the local outbox in the same transaction. The migration backfills active reviews and uses the shard's `review_event_version` sequence for ordering. |
| Booking | migration/V1__baseline.sql | CP 5 · Baseline only. |
| Booking | migration/V2__booking_core.sql | CP 5 · Creates `booking_quote`, `booking_order`, `booking_status_history`, `idempotency_record` and `partner_request`. |
| Booking | migration/V3__paid_booking.sql | CP 5 · Adds provider and room names to quotes and orders, plus payment, review eligibility, reconciliation and refund fields on orders. |
| Booking | migration/V3_1__active_reviews.sql | CP 5 · `booking_active_review` stores the latest `version` and `active` flag for each `(customer_id, platform_id, booking_id)` primary key. Inactive rows guard against stale events. Apply V3.1 before V4 and V5. |
| Payment | migration/V1__baseline.sql | CP 4 · payment_transaction and payment_operation are planned. Recheck M2-19. |
| Membership/Event | migration/V1__baseline.sql | CP 3 and 8 · membership_plan, membership_subscription, regional_event, event_favorite, suggestion_request and member_status_view are planned. Recheck M2-35/36. |
| Membership/Event | migration/V2__membership.sql | CP 3 · `membership_plan` and `membership_subscription`. Prices are integer minor units (`price_minor`, `amount_minor`) with a currency instead of NUMERIC. Partial unique indexes allow one PENDING and one ACTIVE row per customer. Customer and payment IDs are logical references. |
| Membership/Event | migration/V3__purchase_attempt.sql | CP 3 · `attempt_no` and `pay_by` identify the current payment attempt of an open purchase. |
| Membership/Event | migration/V4__membership_customer.sql | CP 3 · New table `membership_customer`, one row per customer from Identity's `customer.activated`, for CP-04. |
| Membership/Event | migration/V5__regional_event.sql | CP 8 · `regional_event` and `event_favorite` with the designed partial unique index on active favourites. `event_city` is new and holds PP's city codes with their country and time zone, so `pp_city_code`, `city_name`, `country_code`, `event_timezone` and `platform_code` leave `regional_event`. `province` is new and `venue` is required. `notification_topic` is dropped because D13 reuses two topics. `lunar_date_note`, `cover_image_url` and the `DRAFT` status are not used. `suggestion_request` follows in V6. |
| Membership/Event | migration/V6__suggestion_request.sql | CP 8 · `suggestion_request` holds one row per PP-07a request. The primary key is the Kafka `correlation_id`. `event_version` detects an edit after the request, and `attempt` with `next_attempt_at` drives the resends. A partial unique index allows one PENDING row per favourite. The FK to `event_favorite` is local. |
| Identity | shard/V4__activation_announcement.sql | `user_account.activation_announced_at` is new. NULL marks an active customer who was not announced yet. |
| Notification | migration/V1__baseline.sql | CP 9 · Baseline only. |
| Notification | migration/V2__notification.sql | CP 9 and A6 · `notification_template` and `notification` follow the design. `attempt_count` and `next_attempt_at` are the email retry columns agreed in #50. The second was called `next_retry_at` there and also holds the time of the first send. `booking_status_seen` is new and keeps the latest handled reservation version per booking (contract §8.16). The FK uses (template_code, channel), so a notification always has its template's channel. Customer and source IDs are logical references. |
| Notification | migration/V3__membership_emails.sql | CP 9 · Two email templates, `MEMBERSHIP_ACTIVATED_EMAIL` and `MEMBERSHIP_EXPIRED_EMAIL`. No new table. |
| Notification | migration/V5__event_suggestions.sql | CP 9 · Adds the nullable `notification.details` (jsonb) with the event, up to two providers and the search link, plus the in-app template `EVENT_SUGGESTIONS`. |
| cp-messaging | messaging/V1__outbox_inbox.sql | A5 · Each primary service DB and each Rating shard has its own `flyway_schema_history_cp_messaging`, `outbox_event` and `inbox_message`. The outbox has a unique message ID and a partial index on unpublished rows. Each Rating shard relays its own outbox to `rs.cp.rating.events`. Booking deduplicates deliveries by `(consumer, message_id)` in its inbox. |

## Rating foreign key and upgrade

The design pair (platform_code, pp_provider_id) maps to (platform_id, provider_id) on review_locator, provider_review_shard and review_record. The FK links the first two tables inside review_directory. New locator inserts copy the pair and shard from the matching persisted route. Archive removes the locator.

Run the directory migration first and pause writes while upgrading both shards. V4 uses MATCH FULL so existing V3 rows can start with both fields null, while half keys and unknown pairs are rejected. The shard migration then fills active locators, creating absent routes from the owning shard and refusing a conflicting route. Replay is safe after a partial run. Investigate any rows returned by this check before sign-off. Missing active rows can indicate stale locators from an interrupted write.

```sql
SELECT l.review_id, l.shard_id
FROM review_locator l
LEFT JOIN provider_review_shard p
  USING (platform_id, provider_id)
WHERE p.shard_id IS DISTINCT FROM l.shard_id;
```

**Follow-up after V4 on Machines 1 and 2** (tracked in [#50](https://github.com/Sys-Arch-Des/Customer-Portal/issues/50)). V4 still allows an entirely null pair and does not enforce shard agreement. Retire old writers, verify both shard backfills and reconcile any rows above against active reviews. Require zero rows before sign-off. In a later release, repeat the check with writes paused, set both locator columns `NOT NULL`, add `UNIQUE (platform_id, provider_id, shard_id)` to provider_review_shard and replace the pair FK with a three-column FK. Test that a null pair and a wrong shard both fail. Directory migrations run before shard backfills, so enforcing this in the same upgrade would reject legacy locators.

Run `mvn -B -pl rating-service -am verify` from `backend` with Java 21 and Docker. In `RatingApplicationTests`, `locatorRequiresTheExactPlatformProviderPair` checks a normal write, an invalid combination of existing keys, a partial key and deletion of the referenced route. `upgradesExistingReviewsAndBackfillsOnlyActiveLocators` checks the V1 upgrade path and archived rows.

## Owner confirmation

Use [#50](https://github.com/Sys-Arch-Des/Customer-Portal/issues/50) for individual confirmations and corrections. Confirmations must come from the owners. A code review or CI result alone does not confirm ownership.

| Owner | Pages and tables to confirm | Status at handoff |
| --- | --- | --- |
| @Dua4Fun | A1/A2, A6 (built from CP 9), planned CP 3 and 8. Named reviewer for the complete record. | Pending |
| @jasonD1101 | A5, CP 4 and 5. Recheck #44 against the merged Booking DDL. | Pending |
| @nobi098 | A3/A4, provider routing, archive and the composite FK. Search has no Flyway schema. | Confirmed 17 Dec 2026 on #50 |

## Shared PMS booking extension (M2-43)

[Booking V7](../../backend/booking-service/src/main/resources/db/migration/V7__shared_pms.sql)
adds nullable external IDs to the existing quote and order. Local rows retain their identifiers.
Each remote ID is unique within the provider platform. HTTP identifiers stay independent of the
PP namespace. The order copies the quote's fulfilment route.
[Booking V8](../../backend/booking-service/src/main/resources/db/migration/V8__pms_refund_reconciliation.sql)
records the effective refund reason and operator ticket. A contradictory snapshot pauses the
reservation in `UNKNOWN_REQUIRES_RECONCILIATION`. The [recovery procedure](../../backend/booking-service/README.md#reconcile-a-conflicting-pms-cancellation)
preserves the original operation IDs and payment key.

```mermaid
erDiagram
    booking_quote ||--o| booking_order : converts
    booking_order ||--o| pms_refund : reserves
    pms_refund ||--|{ pms_refund_id : links
    booking_quote {
        uuid quote_request_id PK
        text platform_code
        text pms_quote_id
        text fulfilment_route
    }
    booking_order {
        uuid booking_id PK
        uuid final_quote_request_id FK
        text platform_code
        text pms_booking_id
        text fulfilment_route
    }
    pms_refund {
        uuid payment_id PK
        uuid order_id FK
        text status
        text reason_code
        text reconciliation_note
        timestamptz due_at
        text reference
        text failure
        timestamptz completed_at
    }
    pms_refund_id {
        text platform PK
        text operation_id PK
        uuid payment_id FK
        jsonb request
    }
    pms_dispatch {
        uuid id PK
        text kind
        uuid business_id
        text kafka_key
        jsonb payload
        int attempts
        timestamptz due_at
    }
    pms_inbox {
        text message_id PK
        timestamptz received_at
    }
```

The dispatch correlation is the primary key. Only one request per operation and business ID can be
open. Acknowledgements and results have no business ID and can be queued independently. Inbox IDs
deduplicate received messages in the same transaction as application state changes.
The payment ID is a logical cross-service reference. [Payment V10](../../backend/payment-service/src/main/resources/db/migration/V10__pms_cancellation.sql)
adds the cancellation reason to the existing refund constraint without relaxing uniqueness.
