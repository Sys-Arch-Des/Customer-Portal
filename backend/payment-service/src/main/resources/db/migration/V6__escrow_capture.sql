-- M2-41 escrow capture (ESCROW.md rules 1, 5 and 6; contract §1.4 CAPTURED_HELD, §8.5 R7).
-- capture_mode (V2) says how the attempt takes the money; authorized_at (V2) is set once PayPal confirms the
-- authorization.

-- The PayPal authorization of an ESCROW attempt (POST /v2/checkout/orders/{id}/authorize). The capture of that
-- authorization stays in psp_capture_reference, as for pay-now.
ALTER TABLE payment_transaction
    ADD COLUMN psp_authorization_reference varchar(100),
    -- Set when CP first asks PayPal to authorize. Like capture_requested_at, the expiry sweep skips such rows: PayPal
    -- may hold an authorization that CP must void.
    ADD COLUMN authorize_requested_at      timestamptz,
    ADD CONSTRAINT payment_transaction_psp_authorization_uk UNIQUE (gateway, psp_authorization_reference),
    ADD CONSTRAINT payment_transaction_authorization_escrow_ck
        CHECK (psp_authorization_reference IS NULL OR capture_mode = 'ESCROW');

-- The sweep also asks about escrow attempts whose authorization or capture request was left by a crashed worker.
DROP INDEX payment_transaction_reconcile_idx;
CREATE INDEX payment_transaction_reconcile_idx
    ON payment_transaction (next_reconcile_at)
    WHERE status IN ('PAYMENT_PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
       OR (status = 'PAYER_ACTION_REQUIRED'
           AND (capture_requested_at IS NOT NULL OR authorize_requested_at IS NOT NULL));

-- An escrow order keeps the mode of its first attempt (HTTP-30): the earliest attempt per order is read by index.
CREATE INDEX payment_transaction_order_created_idx ON payment_transaction (purpose, purpose_ref_id, created_at);
