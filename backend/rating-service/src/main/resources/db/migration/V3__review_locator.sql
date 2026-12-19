-- Only active review IDs are needed to select a customer's shards. The review
-- itself (including ownership checks) remains authoritative on its shard.
CREATE TABLE review_locator (
    review_id text PRIMARY KEY,
    customer_id text NOT NULL,
    shard_id smallint NOT NULL CHECK (shard_id IN (1, 2))
);
CREATE INDEX customer_review_shards ON review_locator (customer_id, shard_id);
