-- M2-40 customer cancellation (HTTP-22 / PP-05, contract §8.13, PP v0.6 §4.7) and the payment mirror PP sends with
-- every reservation snapshot (PP v0.6 §4.5 `payment`), so CP can show the return outcome separately (§8.10).

-- One row per cancellation request. cancellation_id is PP's idempotency key with platformId and never changes for
-- the request: a lost reply is resent with the same cancellationId, never with a new one.
CREATE TABLE booking_cancellation (
    cancellation_id uuid PRIMARY KEY,
    order_id        uuid NOT NULL REFERENCES booking_order (booking_id),
    pp_booking_id   varchar(64) NOT NULL,
    customer_id     uuid NOT NULL,
    reason          varchar(500),
    status          varchar(10) NOT NULL CHECK (status IN ('REQUESTED', 'ACCEPTED', 'REFUSED')),
    -- PP's final refusal: BOOKING_NOT_CANCELLABLE, NOT_BOOKING_OWNER or BOOKING_NOT_FOUND.
    refusal_code    varchar(40),
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CHECK ((status = 'REFUSED') = (refusal_code IS NOT NULL))
);
-- At most one open request per booking; a second Idempotency-Key gets the open one back.
CREATE UNIQUE INDEX booking_cancellation_open ON booking_cancellation (order_id) WHERE status = 'REQUESTED';
CREATE INDEX booking_cancellation_order ON booking_cancellation (order_id, created_at DESC);

ALTER TABLE partner_request ADD COLUMN cancellation_id uuid REFERENCES booking_cancellation (cancellation_id);
CREATE INDEX partner_request_cancellation ON partner_request (cancellation_id) WHERE cancellation_id IS NOT NULL;

-- Payment mirror of the newest applied snapshot (CP-01, PP-04 accepted reply, PP-06b, PP-05 reply). Written only
-- with a newer reservationVersion, like the reservation itself (PP v0.6 §4.10).
ALTER TABLE booking_order
    ADD COLUMN pp_payment_status       varchar(40),
    ADD COLUMN return_payout_status    varchar(40) CHECK (return_payout_status IN ('NOT_REQUIRED', 'PENDING',
                                           'SUCCEEDED', 'FAILED', 'UNSUPPORTED', 'UNKNOWN_REQUIRES_RECONCILIATION')),
    ADD COLUMN return_payout_reference varchar(100),
    ADD COLUMN refund_reference        varchar(100),
    ADD COLUMN payment_mirror_at       timestamptz;
