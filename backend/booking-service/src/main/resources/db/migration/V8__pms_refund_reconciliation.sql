-- Keep the captured payment and immutable request aliases through manual review.
ALTER TABLE pms_refund DROP CONSTRAINT pms_refund_status_check,
    ADD CONSTRAINT pms_refund_status_check CHECK
        (status IN ('PENDING','UNKNOWN_REQUIRES_RECONCILIATION','SUCCEEDED','FAILED')),
    ADD COLUMN reason_code text CHECK (reason_code IN ('CUSTOMER_CANCELLED','PROVIDER_CANCELLED')),
    ADD COLUMN reconciliation_note text;

-- V7 allowed only aliases with the same reason for a payment.
UPDATE pms_refund r SET reason_code = (
    SELECT DISTINCT request->>'reasonCode' FROM pms_refund_id WHERE payment_id=r.payment_id
);
ALTER TABLE pms_refund ALTER COLUMN reason_code SET NOT NULL;

-- Operator only, after checking the PP and Payment records. No new PSP key or reservation.
CREATE FUNCTION resume_pms_refund(winner uuid, expected_version bigint, corrected_id text, ticket text)
RETURNS boolean LANGUAGE plpgsql AS $$
DECLARE
    snapshot booking_order%ROWTYPE;
BEGIN
    SELECT b.* INTO snapshot FROM booking_order b
    JOIN pms_refund r ON r.order_id=b.booking_id AND r.payment_id=b.payment_id
    WHERE b.payment_id=winner FOR UPDATE OF b;
    IF NOT FOUND OR snapshot.last_pp_outcome_version IS DISTINCT FROM expected_version
        OR nullif(btrim(ticket), '') IS NULL THEN
        RETURN false;
    END IF;
    UPDATE pms_refund r SET status='PENDING', failure=NULL, due_at=now(),
        reason_code=i.request->>'reasonCode', reconciliation_note=ticket
    FROM pms_refund_id i
    WHERE r.payment_id=winner AND r.order_id=snapshot.booking_id
      AND r.status='UNKNOWN_REQUIRES_RECONCILIATION' AND r.failure='PAYMENT_MISMATCH'
      AND i.payment_id=winner AND i.platform=snapshot.platform_code AND i.operation_id=corrected_id
      AND i.request->>'reasonCode'=CASE snapshot.pp_reservation_status
          WHEN 'CANCELLED_BY_CUSTOMER' THEN 'CUSTOMER_CANCELLED'
          WHEN 'CANCELLED_BY_PROVIDER' THEN 'PROVIDER_CANCELLED' END;
    RETURN FOUND;
END;
$$;
REVOKE EXECUTE ON FUNCTION resume_pms_refund(uuid,bigint,text,text) FROM PUBLIC;
