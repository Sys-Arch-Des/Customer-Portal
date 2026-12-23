-- M2-30 paid booking: PP-04 after the verified winner, CP-01 snapshots, PP-06b reconciliation and the one refund
-- after a definitive rejection (contract §8.5–§8.7, §8.11). Plus the optional PP-08 display names (D26).

-- D26: names shown at quote time, when PP sends them. Notification uses provider_name (§8.16).
ALTER TABLE booking_quote ADD COLUMN provider_name varchar(200), ADD COLUMN room_name varchar(200);
ALTER TABLE booking_order ADD COLUMN provider_name varchar(200), ADD COLUMN room_name varchar(200);

-- The winning payment (payment.attempt.succeeded, M2-19) that PP-04 asserts.
ALTER TABLE booking_order
    ADD COLUMN payment_capture_reference varchar(100),
    ADD COLUMN payment_merchant_reference varchar(100),
    ADD COLUMN gateway_amount_minor      bigint,
    ADD COLUMN gateway_currency          char(3),
    ADD COLUMN paid_at                   timestamptz;

-- The latest PP reservation snapshot (last_pp_outcome_version already holds its reservationVersion).
ALTER TABLE booking_order
    ADD COLUMN pp_review_eligibility   varchar(16) CHECK (pp_review_eligibility IN ('ELIGIBLE', 'NOT_ELIGIBLE')),
    ADD COLUMN pp_review_eligible_from timestamptz,
    ADD COLUMN pp_property_time_zone   varchar(64);

-- PP-04 had no definitive answer: PP-06b is asked again at reconcile_next_at (§8.7). Never a refund here.
ALTER TABLE booking_order
    ADD COLUMN reconcile_next_at  timestamptz,
    ADD COLUMN reconcile_attempts int NOT NULL DEFAULT 0;

-- The one refund after a definitive rejection (§8.6). operation_id is refund-<orderId>-v1 and never changes.
ALTER TABLE booking_order
    ADD COLUMN rejection_code            varchar(40),
    ADD COLUMN compensation_operation_id varchar(80) UNIQUE,
    ADD COLUMN compensation_reference    varchar(100),
    ADD COLUMN compensation_failure      varchar(60),
    ADD COLUMN compensation_next_at      timestamptz,
    ADD COLUMN compensation_attempts     int NOT NULL DEFAULT 0,
    ADD CONSTRAINT booking_order_compensation_needs_rejection
        CHECK (compensation_operation_id IS NULL OR rejection_code IS NOT NULL);

CREATE INDEX booking_order_reconcile ON booking_order (reconcile_next_at) WHERE status = 'RECONCILIATION_REQUIRED';
CREATE INDEX booking_order_compensation ON booking_order (compensation_next_at) WHERE status = 'COMPENSATION_PENDING';
CREATE INDEX partner_request_booking ON partner_request (booking_id) WHERE booking_id IS NOT NULL;
CREATE INDEX partner_request_pending ON partner_request (next_retry_at) WHERE status = 'PENDING';
