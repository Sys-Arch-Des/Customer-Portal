-- M2-30: one refund of a booking's winning capture after PP definitively rejected the order (contract §8.6).
-- Booking chooses operation_id (refund-<orderId>-v1) and repeats it on every retry; PayPal sees it as
-- PayPal-Request-Id, so a retry never refunds twice.
CREATE TABLE payment_refund (
    operation_id          varchar(80)  PRIMARY KEY,
    payment_id            uuid         NOT NULL UNIQUE REFERENCES payment_transaction (payment_id),
    order_id              uuid         NOT NULL,
    amount_minor          bigint       NOT NULL CHECK (amount_minor > 0),
    currency              char(3)      NOT NULL,
    reason_code           varchar(40)  NOT NULL,
    status                varchar(10)  NOT NULL CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED')),
    psp_refund_reference  varchar(100),
    failure_code          varchar(60),
    attempt_count         int          NOT NULL DEFAULT 0,
    created_at            timestamptz  NOT NULL DEFAULT now(),
    updated_at            timestamptz  NOT NULL DEFAULT now(),
    completed_at          timestamptz,
    CHECK ((status = 'PENDING') = (completed_at IS NULL))
);
