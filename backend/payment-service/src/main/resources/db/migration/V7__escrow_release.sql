-- Freeze the exact merchant request before the first POST, including its registered destination.
ALTER TABLE payment_operation ADD COLUMN release_payload text;
ALTER TABLE payment_transaction ADD COLUMN escrow_refund_guard boolean NOT NULL DEFAULT false;
CREATE UNIQUE INDEX one_live_release ON payment_operation(payment_id)
 WHERE operation = 'RELEASE' AND status IN ('PENDING','UNKNOWN_REQUIRES_RECONCILIATION','SUCCEEDED');
