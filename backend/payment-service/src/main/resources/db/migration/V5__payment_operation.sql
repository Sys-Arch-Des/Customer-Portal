-- M2-40: PP-09 payment operations for accepted bookings, their CP-05 results and the provider account registry
-- (contract §8.8, D9, D17). Cross-service IDs (order_id, booking_id, provider IDs) are logical references.

-- PayPal's payer ID of the capture (payer.payer_id): the receiver of a RETURN_PAYOUT to the customer.
ALTER TABLE payment_transaction ADD COLUMN payer_reference varchar(100);

-- Provider accounts registered by Team 13's operator hand-over (§8.8). Secrets never live here: secret_ref is the
-- file name in CP's secret store, masked_reference the last four characters of the client ID or receiver.
-- Removal is status DISABLED, so past operations stay explainable.
CREATE TABLE provider_account (
    platform_code    varchar(64)  NOT NULL,
    pp_provider_id   varchar(100) NOT NULL,
    gateway          varchar(16)  NOT NULL CHECK (gateway IN ('PAYPAL')),
    purpose          varchar(16)  NOT NULL CHECK (purpose IN ('RETURN_SOURCE', 'RELEASE_PAYEE')),
    status           varchar(10)  NOT NULL CHECK (status IN ('ACTIVE', 'DISABLED')),
    -- RELEASE_PAYEE only: the PayPal receiver and its type. NULL for RETURN_SOURCE.
    receiver         varchar(254),
    receiver_type    varchar(10)  CHECK (receiver_type IN ('EMAIL', 'PAYPAL_ID')),
    -- RETURN_SOURCE only: file with the provider app's client ID and secret.
    secret_ref       varchar(200),
    masked_reference varchar(8),
    created_at       timestamptz  NOT NULL DEFAULT now(),
    updated_at       timestamptz  NOT NULL DEFAULT now(),
    PRIMARY KEY (platform_code, pp_provider_id, gateway, purpose),
    CONSTRAINT provider_account_return_source_ck CHECK (purpose <> 'RETURN_SOURCE'
        OR (receiver IS NULL AND receiver_type IS NULL AND (status = 'DISABLED' OR secret_ref IS NOT NULL))),
    CONSTRAINT provider_account_release_payee_ck CHECK (purpose <> 'RELEASE_PAYEE'
        OR (secret_ref IS NULL AND (status = 'DISABLED' OR (receiver IS NOT NULL AND receiver_type IS NOT NULL)))),
    CONSTRAINT provider_account_active_masked_ck CHECK (status = 'DISABLED' OR masked_reference IS NOT NULL)
);

-- One PP-09 command, keyed by PP's operationId. The request hash covers the whole payload, so the same
-- operationId or idempotencyKey with another payload is IDEMPOTENCY_CONFLICT. CP-05 is written to the outbox in
-- the transaction that sets a final status (result_message_id), exactly once.
CREATE TABLE payment_operation (
    operation_id                 varchar(120) PRIMARY KEY,
    idempotency_key              varchar(160) NOT NULL UNIQUE,
    request_hash                 char(64)     NOT NULL,
    correlation_id               varchar(120) NOT NULL,
    operation                    varchar(16)  NOT NULL CHECK (operation IN (
                                     'VOID', 'REFUND', 'RETURN_PAYOUT', 'RELEASE', 'PAYOUT', 'QUERY')),
    order_id                     uuid         NOT NULL,
    booking_id                   varchar(100) NOT NULL,
    cp_payment_id                uuid         NOT NULL,
    payment_provider             varchar(16)  NOT NULL,
    source_account_owner         varchar(40),
    provider_id                  varchar(100) NOT NULL,
    original_capture_reference   varchar(100),
    amount_minor                 bigint       NOT NULL,
    currency                     char(3)      NOT NULL,
    reason_code                  varchar(40),
    status                       varchar(40)  NOT NULL CHECK (status IN (
                                     'PENDING', 'SUCCEEDED', 'FAILED', 'UNSUPPORTED',
                                     'UNKNOWN_REQUIRES_RECONCILIATION')),
    -- From Booking's accepted-booking binding (R4), kept for retries.
    binding_checked_at           timestamptz,
    platform_id                  varchar(64),
    -- The winning payment the operation moves money for (payment_transaction.payment_id = cp_payment_id).
    payment_id                   uuid REFERENCES payment_transaction (payment_id),
    -- Set before the first PSP request; from then on only the same request ID is repeated.
    psp_requested_at             timestamptz,
    -- PayPal batch ID of a RETURN_PAYOUT, read again by the sweep.
    psp_batch_reference          varchar(100),
    -- The one reference of this operation's PSP result (refund ID or payout item ID); its meaning is `operation`.
    provider_operation_reference varchar(100),
    failure_code                 varchar(60),
    -- Only the worker holding the lease calls Booking or the PSP for this operation.
    lease_id                     uuid,
    lease_until                  timestamptz,
    attempt_count                int          NOT NULL DEFAULT 0,
    next_attempt_at              timestamptz,
    result_message_id            varchar(64),
    created_at                   timestamptz  NOT NULL DEFAULT now(),
    updated_at                   timestamptz  NOT NULL DEFAULT now(),
    completed_at                 timestamptz,
    CONSTRAINT payment_operation_final_ck CHECK (
        (status IN ('SUCCEEDED', 'FAILED', 'UNSUPPORTED')) = (completed_at IS NOT NULL AND result_message_id IS NOT NULL))
);

CREATE INDEX payment_operation_open_idx ON payment_operation (next_attempt_at)
    WHERE status IN ('PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION');

CREATE INDEX payment_operation_payment_idx ON payment_operation (payment_id) WHERE payment_id IS NOT NULL;
