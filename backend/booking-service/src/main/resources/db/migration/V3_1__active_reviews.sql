-- Keep archived rows as version markers so an older creation cannot resurrect a review.
CREATE TABLE booking_active_review (
    customer_id text NOT NULL,
    platform_id text NOT NULL,
    booking_id text NOT NULL,
    version bigint NOT NULL,
    active boolean NOT NULL,
    PRIMARY KEY (customer_id, platform_id, booking_id)
);
