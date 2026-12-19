-- M2-19 Payment core: PayPal pay-now attempts and verified gateway events (ERD page "CP · Payments").
-- Cross-service IDs (customer_id, purpose_ref_id) are logical references without foreign keys.

CREATE TABLE payment_transaction (
    payment_id            uuid PRIMARY KEY,
    customer_id           uuid         NOT NULL,
    purpose               varchar(16)  NOT NULL CHECK (purpose IN ('BOOKING', 'MEMBERSHIP')),
    -- orderId for BOOKING, purchase ID for MEMBERSHIP.
    purpose_ref_id        uuid         NOT NULL,
    amount_minor          bigint       NOT NULL CHECK (amount_minor > 0),
    currency              char(3)      NOT NULL,
    gateway               varchar(16)  NOT NULL CHECK (gateway IN ('PAYPAL')),
    capture_mode          varchar(10)  NOT NULL DEFAULT 'PAY_NOW' CHECK (capture_mode IN ('PAY_NOW', 'ESCROW')),
    status                varchar(40)  NOT NULL CHECK (status IN (
                              'CREATED', 'PAYER_ACTION_REQUIRED', 'PAYMENT_PENDING', 'SUCCEEDED', 'CAPTURED_HELD',
                              'FAILED', 'EXPIRED', 'VOID_PENDING', 'VOIDED', 'REFUND_PENDING', 'REFUNDED',
                              'REFUND_FAILED', 'UNKNOWN_REQUIRES_RECONCILIATION')),
    -- Caller key: Booking sends booking-<orderId>-attempt-1; HTTP-30 will send the customer's Idempotency-Key.
    idempotency_key       varchar(120) NOT NULL,
    request_hash          char(64)     NOT NULL,
    -- The checkout must finish before the quote hold ends; Payment never captures after pay_by.
    pay_by                timestamptz  NOT NULL,
    psp_order_reference   varchar(100),
    checkout_url          text,
    -- Set when CP first asks PayPal to capture. The expiry sweep skips such rows: money may have moved.
    capture_requested_at  timestamptz,
    -- Per-attempt capture lease: only the worker holding it may send a capture POST (two workers never overlap).
    capture_lease_id      uuid,
    capture_lease_until   timestamptz,
    psp_capture_reference varchar(100),
    gateway_amount_minor  bigint,
    gateway_currency      char(3),
    failure_code          varchar(60),
    failure_message       varchar(500),
    -- The one verified attempt that may be handed to Booking for PP-04 (contract §8.4).
    winner                boolean      NOT NULL DEFAULT false,
    authorized_at         timestamptz,
    captured_at           timestamptz,
    created_at            timestamptz  NOT NULL DEFAULT now(),
    updated_at            timestamptz  NOT NULL DEFAULT now(),
    CONSTRAINT payment_transaction_idempotency_uk UNIQUE (customer_id, idempotency_key),
    CONSTRAINT payment_transaction_psp_order_uk UNIQUE (gateway, psp_order_reference),
    CONSTRAINT payment_transaction_psp_capture_uk UNIQUE (gateway, psp_capture_reference),
    CONSTRAINT payment_transaction_winner_captured CHECK (NOT winner OR psp_capture_reference IS NOT NULL)
);

-- One verified winner per order or purchase.
CREATE UNIQUE INDEX payment_transaction_one_winner
    ON payment_transaction (purpose, purpose_ref_id) WHERE winner;

-- At most one attempt per order whose outcome is still open (409 PAYMENT_ATTEMPT_IN_PROGRESS).
CREATE UNIQUE INDEX payment_transaction_one_open
    ON payment_transaction (purpose, purpose_ref_id)
    WHERE status IN ('CREATED', 'PAYER_ACTION_REQUIRED', 'PAYMENT_PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION');

CREATE INDEX payment_transaction_expiry_idx
    ON payment_transaction (pay_by)
    WHERE status IN ('CREATED', 'PAYER_ACTION_REQUIRED') AND capture_requested_at IS NULL;

-- Verified PayPal webhook deliveries, deduplicated by PayPal's event ID.
CREATE TABLE payment_gateway_event (
    gateway      varchar(16)  NOT NULL CHECK (gateway IN ('PAYPAL')),
    event_id     varchar(100) NOT NULL,
    event_type   varchar(100) NOT NULL,
    resource_id  varchar(100),
    payment_id   uuid REFERENCES payment_transaction (payment_id),
    received_at  timestamptz  NOT NULL DEFAULT now(),
    processed_at timestamptz,
    PRIMARY KEY (gateway, event_id)
);
