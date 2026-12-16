-- Upgrade V1 installations in the shard's Flyway transaction. The archive keeps
-- the original timestamps and IDs, but allows multiple past reviews per stay.
DROP VIEW archived_review;
CREATE TABLE archived_review (LIKE review_record INCLUDING CONSTRAINTS);
ALTER TABLE archived_review ADD PRIMARY KEY (review_id), ALTER COLUMN archived_at SET NOT NULL;

WITH previous AS (
    DELETE FROM review_record WHERE archived_at IS NOT NULL RETURNING *
)
INSERT INTO archived_review SELECT * FROM previous;

DROP VIEW review;
ALTER TABLE review_record DROP COLUMN archived_at;
-- Dropping archived_at also drops the three partial indexes that referenced it.
CREATE UNIQUE INDEX one_active_review_per_stay ON review_record (platform_id, source_booking_id);
CREATE INDEX provider_reviews ON review_record (platform_id, provider_id, created_at DESC, review_id DESC);
CREATE INDEX customer_reviews ON review_record (customer_id, created_at DESC, review_id DESC);
CREATE VIEW review AS SELECT * FROM review_record;
