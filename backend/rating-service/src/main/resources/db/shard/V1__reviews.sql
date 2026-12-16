-- Booking and customer IDs are external references. Keep the whole aggregate in one row.
CREATE TABLE review_record (
    review_id text COLLATE "C" PRIMARY KEY,
    platform_id text NOT NULL,
    provider_id text NOT NULL,
    provider_name text NOT NULL,
    customer_id text NOT NULL,
    source_booking_id text NOT NULL,
    reservation_version bigint NOT NULL,
    overall smallint NOT NULL CHECK (overall BETWEEN 1 AND 5),
    comment text,
    category_ratings jsonb NOT NULL CHECK (jsonb_typeof(category_ratings) = 'array'),
    created_at timestamptz NOT NULL DEFAULT now(),
    updated_at timestamptz NOT NULL DEFAULT now(),
    archived_at timestamptz
);

CREATE UNIQUE INDEX one_active_review_per_stay ON review_record (platform_id, source_booking_id)
    WHERE archived_at IS NULL;
CREATE INDEX provider_reviews ON review_record (platform_id, provider_id, created_at DESC, review_id DESC)
    WHERE archived_at IS NULL;
CREATE INDEX customer_reviews ON review_record (customer_id, created_at DESC, review_id DESC)
    WHERE archived_at IS NULL;

CREATE VIEW review AS SELECT * FROM review_record WHERE archived_at IS NULL;
CREATE VIEW archived_review AS SELECT * FROM review_record WHERE archived_at IS NOT NULL;
