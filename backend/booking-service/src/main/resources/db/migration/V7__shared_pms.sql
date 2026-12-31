-- CP-facing IDs remain unambiguous when both PPs use the same entityId.
ALTER TABLE booking_quote ADD COLUMN pms_quote_id text;
ALTER TABLE booking_order ADD COLUMN pms_booking_id text;
CREATE UNIQUE INDEX pms_quote_key ON booking_quote(platform_code, pms_quote_id);
CREATE UNIQUE INDEX pms_booking_key ON booking_order(platform_code, pms_booking_id);

-- Separate from the Machine 4 outbox. A request remains here until a definitive reply or timeout.
CREATE TABLE pms_dispatch (
    id uuid PRIMARY KEY,
    kind text NOT NULL,
    business_id uuid,
    kafka_key text NOT NULL,
    payload jsonb NOT NULL,
    attempts integer NOT NULL DEFAULT 0,
    due_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX pms_dispatch_due ON pms_dispatch(due_at);
CREATE UNIQUE INDEX pms_open_call ON pms_dispatch(kind, business_id) WHERE business_id IS NOT NULL;

-- One reservation per winning payment, multiple PP-scoped aliases.
CREATE TABLE pms_refund (
    payment_id uuid PRIMARY KEY,
    order_id uuid NOT NULL UNIQUE REFERENCES booking_order(booking_id),
    status text NOT NULL CHECK (status IN ('PENDING','SUCCEEDED','FAILED')),
    due_at timestamptz NOT NULL DEFAULT now(),
    reference text,
    failure text,
    completed_at timestamptz
);
CREATE TABLE pms_refund_id (
    platform text NOT NULL,
    operation_id text NOT NULL,
    payment_id uuid NOT NULL REFERENCES pms_refund(payment_id),
    request jsonb NOT NULL,
    PRIMARY KEY(platform, operation_id)
);

CREATE INDEX pms_refund_aliases ON pms_refund_id(payment_id);

-- Replay protection shares the transaction with domain changes. Retain for at least 14 days (§4.5).
CREATE TABLE pms_inbox (
    message_id text PRIMARY KEY,
    received_at timestamptz NOT NULL DEFAULT now()
);
