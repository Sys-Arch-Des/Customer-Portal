-- Keep payment_refund.payment_id unique across every full refund path.
ALTER TABLE payment_refund DROP CONSTRAINT payment_refund_reason_ck;
ALTER TABLE payment_refund ADD CONSTRAINT payment_refund_reason_ck
    CHECK (reason_code IN ('BOOKING_REJECTED', 'LATE_SUCCESS_REQUIRES_COMPENSATION', 'PMS_CANCELLATION'));
