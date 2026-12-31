CREATE TABLE membership_customer (
    -- Logical reference to Identity.
    customer_id     uuid            PRIMARY KEY,
    activated_at    timestamptz     NOT NULL,
    created_at      timestamptz     NOT NULL DEFAULT now()
);