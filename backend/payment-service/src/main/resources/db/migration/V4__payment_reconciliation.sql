-- M2-31: retries and reconciliation (contract §8.4, D5a, D5b, D19).

-- The reconciliation sweep asks PayPal again about attempts whose outcome is open, with a capped backoff.
ALTER TABLE payment_transaction
    ADD COLUMN reconcile_attempts int NOT NULL DEFAULT 0,
    ADD COLUMN next_reconcile_at  timestamptz;

CREATE INDEX payment_transaction_reconcile_idx
    ON payment_transaction (next_reconcile_at)
    WHERE status IN ('PAYMENT_PENDING', 'UNKNOWN_REQUIRES_RECONCILIATION')
       OR (status = 'PAYER_ACTION_REQUIRED' AND capture_requested_at IS NOT NULL);

-- A late extra success is refunded by Payment itself (reason LATE_SUCCESS_REQUIRES_COMPENSATION, operation
-- late-<paymentId>-v1); Booking's refunds after a PP rejection keep reason BOOKING_REJECTED.
ALTER TABLE payment_refund
    ADD CONSTRAINT payment_refund_reason_ck
        CHECK (reason_code IN ('BOOKING_REJECTED', 'LATE_SUCCESS_REQUIRES_COMPENSATION'));

CREATE INDEX payment_refund_pending_idx ON payment_refund (updated_at) WHERE status = 'PENDING';
