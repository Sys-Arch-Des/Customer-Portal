CREATE TABLE provider_review_shard (
    platform_id text NOT NULL,
    provider_id text NOT NULL,
    shard_id smallint NOT NULL CHECK (shard_id IN (1, 2)),
    PRIMARY KEY (platform_id, provider_id)
);

-- M2-24 stub. Populated only by trusted fixtures until Booking supplies verified CP-01 evidence.
CREATE TABLE review_eligibility (
    source_booking_id text PRIMARY KEY,
    customer_id text NOT NULL,
    platform_id text NOT NULL,
    provider_id text NOT NULL,
    provider_name text NOT NULL,
    reservation_status text NOT NULL,
    eligibility_status text NOT NULL,
    review_eligible_from timestamptz,
    reservation_version bigint NOT NULL CHECK (reservation_version > 0)
);

CREATE TABLE feedback_option (
    option_id text PRIMARY KEY,
    category text NOT NULL,
    star_group text NOT NULL,
    label text NOT NULL
);

INSERT INTO feedback_option VALUES
    ('svc-low-1', 'SERVICE', '1-2', 'Slow service'),
    ('svc-low-2', 'SERVICE', '1-2', 'Requests left unanswered'),
    ('svc-mid-1', 'SERVICE', '3', 'Average service'),
    ('svc-mid-2', 'SERVICE', '3', 'Some delays'),
    ('svc-high-1', 'SERVICE', '4-5', 'Quick service'),
    ('svc-high-2', 'SERVICE', '4-5', 'Convenient service'),
    ('friend-low-1', 'FRIENDLINESS', '1-2', 'Unwelcoming staff'),
    ('friend-low-2', 'FRIENDLINESS', '1-2', 'Hard to approach'),
    ('friend-mid-1', 'FRIENDLINESS', '3', 'Polite staff'),
    ('friend-mid-2', 'FRIENDLINESS', '3', 'Limited interaction'),
    ('friend-high-1', 'FRIENDLINESS', '4-5', 'Friendly staff'),
    ('friend-high-2', 'FRIENDLINESS', '4-5', 'Warm welcome'),
    ('room-low-1', 'ROOM', '1-2', 'Noisy room'),
    ('room-low-2', 'ROOM', '1-2', 'Poor cleanliness'),
    ('room-mid-1', 'ROOM', '3', 'Basic amenities'),
    ('room-mid-2', 'ROOM', '3', 'Average comfort'),
    ('room-high-1', 'ROOM', '4-5', 'Clean room'),
    ('room-high-2', 'ROOM', '4-5', 'Comfortable bed');
