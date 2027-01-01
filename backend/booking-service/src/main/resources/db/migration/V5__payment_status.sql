-- M2-41: the status of the verified winning payment, sent unchanged as PP-04 paymentStatus (contract §8.5 R7).
-- SUCCEEDED for pay-now, CAPTURED_HELD for escrow. NULL for orders verified before M2-41, which were all pay-now.
-- pp_payment_status (V4) stays PP's mirror and is not reused for this.
ALTER TABLE booking_order
    ADD COLUMN payment_status varchar(20) CHECK (payment_status IN ('SUCCEEDED', 'CAPTURED_HELD'));
