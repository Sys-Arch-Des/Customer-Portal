ALTER TABLE membership_subscription
    ADD COLUMN attempt_no   integer     NOT NULL DEFAULT 0 CHECK (attempt_no >= 0),
    ADD COLUMN pay_by       timestamptz,
    ADD CONSTRAINT membership_attempt_pay_by_ck CHECK (attempt_no = 0 OR pay_by IS NOT NULL);
