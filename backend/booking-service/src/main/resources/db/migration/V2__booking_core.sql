-- M2-20 Booking core (ERD page "CP · Booking"). Quote bindings, orders, status history,
-- HTTP-19 idempotency records and partner requests. Amounts are integer minor units.
-- Cross-service and cross-portal IDs are logical references, never foreign keys.
-- Platform codes are varchar(32): the wire value 'platform-14' does not fit the ERD's VARCHAR(10).

-- One row per CP quote request (PP-08 quoteRequestId). Keeps the PP quote that HTTP-19 binds to.
CREATE TABLE booking_quote (
    quote_request_id       uuid PRIMARY KEY,
    customer_id            uuid NOT NULL,
    request_hash           char(64) NOT NULL,
    platform_code          varchar(32) NOT NULL,
    fulfilment_route       text NOT NULL DEFAULT 'SQUAD_PP' CHECK (fulfilment_route IN ('SQUAD_PP', 'SHARED_PMS')),
    pp_room_id             varchar(64) NOT NULL,
    check_in_date          date NOT NULL,
    check_out_date         date NOT NULL,
    room_quantity          int NOT NULL,
    adult_count            int NOT NULL,
    child_count            int NOT NULL,
    status                 text NOT NULL CHECK (status IN ('REQUESTED', 'HELD', 'UNAVAILABLE', 'UNKNOWN',
                               'RELEASE_REQUESTED', 'RELEASED', 'EXPIRED', 'CONVERTED')),
    error_code             varchar(40),
    pp_quote_id            varchar(64) UNIQUE,
    pp_provider_id         varchar(64),
    pp_branch_id           varchar(64),
    membership_tier        varchar(10) CHECK (membership_tier IN ('STANDARD', 'PREMIUM')),
    pp_discount_package_id varchar(64),
    currency               char(3),
    subtotal_minor         bigint,
    discount_minor         bigint,
    total_minor            bigint,
    expires_at             timestamptz,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    CHECK (check_out_date > check_in_date),
    CHECK (adult_count >= 1 AND child_count >= 0 AND room_quantity >= 1
        AND room_quantity <= adult_count + child_count),
    CHECK (status IN ('REQUESTED', 'UNAVAILABLE', 'UNKNOWN')
        OR (pp_quote_id IS NOT NULL AND pp_provider_id IS NOT NULL AND pp_branch_id IS NOT NULL
            AND membership_tier IS NOT NULL AND currency IS NOT NULL AND total_minor IS NOT NULL
            AND expires_at IS NOT NULL)),
    CHECK (total_minor IS NULL OR (discount_minor >= 0 AND total_minor >= 0
        AND subtotal_minor - discount_minor = total_minor))
);
CREATE INDEX booking_quote_customer ON booking_quote (customer_id, created_at DESC);

CREATE TABLE booking_order (
    booking_id              uuid PRIMARY KEY,
    customer_id             uuid NOT NULL,
    origin_platform         varchar(32) NOT NULL,
    platform_code           varchar(32) NOT NULL,
    fulfilment_route        text NOT NULL CHECK (fulfilment_route IN ('SQUAD_PP', 'SHARED_PMS')),
    final_quote_request_id  uuid NOT NULL REFERENCES booking_quote (quote_request_id),
    pp_quote_id             varchar(64) NOT NULL UNIQUE,
    pp_provider_id          varchar(64) NOT NULL,
    pp_branch_id            varchar(64) NOT NULL,
    pp_room_id              varchar(64) NOT NULL,
    pp_reservation_id       varchar(64),
    pp_reservation_status   text CHECK (pp_reservation_status IN ('PENDING', 'APPROVED', 'CANCELLED_BY_CUSTOMER',
                                'CANCELLED_BY_PROVIDER', 'COMPLETED')),
    membership_tier         varchar(10) NOT NULL CHECK (membership_tier IN ('STANDARD', 'PREMIUM')),
    pp_discount_package_id  varchar(64),
    check_in_date           date NOT NULL,
    check_out_date          date NOT NULL,
    room_quantity           int NOT NULL,
    adult_count             int NOT NULL,
    child_count             int NOT NULL,
    currency                char(3) NOT NULL,
    subtotal_minor          bigint NOT NULL,
    discount_minor          bigint NOT NULL,
    total_minor             bigint NOT NULL,
    quote_expires_at        timestamptz NOT NULL,
    payment_provider        varchar(10) NOT NULL CHECK (payment_provider IN ('PAYPAL')),
    payment_id              uuid,
    status                  text NOT NULL CHECK (status IN ('PAYMENT_PENDING', 'PAYMENT_VERIFIED',
                                'BOOKING_SUBMISSION_PENDING', 'BOOKING_ACCEPTED', 'BOOKING_REJECTED',
                                'COMPENSATION_PENDING', 'COMPENSATED', 'COMPENSATION_FAILED',
                                'RECONCILIATION_REQUIRED')),
    -- Set when Payment definitively refused the checkout (no money taken): the quote hold is released with
    -- PP-10 ORDER_CLOSED_NO_PAYMENT and the customer requests a new quote (§8.9).
    closed_at               timestamptz,
    close_reason            varchar(60),
    last_pp_outcome_version bigint NOT NULL DEFAULT 0,
    version                 bigint NOT NULL DEFAULT 0,
    created_at              timestamptz NOT NULL DEFAULT now(),
    updated_at              timestamptz NOT NULL DEFAULT now(),
    CHECK (check_out_date > check_in_date),
    CHECK (adult_count >= 1 AND child_count >= 0 AND room_quantity >= 1
        AND room_quantity <= adult_count + child_count),
    CHECK (discount_minor >= 0 AND total_minor >= 0 AND subtotal_minor - discount_minor = total_minor),
    CHECK ((closed_at IS NULL) = (close_reason IS NULL)),
    CHECK (closed_at IS NULL OR (status = 'PAYMENT_PENDING' AND payment_id IS NULL))
);
CREATE UNIQUE INDEX booking_order_reservation ON booking_order (platform_code, pp_reservation_id)
    WHERE pp_reservation_id IS NOT NULL;
CREATE INDEX booking_order_customer ON booking_order (customer_id, created_at DESC);

CREATE TABLE booking_status_history (
    history_id         bigserial PRIMARY KEY,
    booking_id         uuid NOT NULL REFERENCES booking_order (booking_id),
    from_status        text,
    to_status          text NOT NULL,
    actor              varchar(12) NOT NULL CHECK (actor IN ('CUSTOMER', 'RECEPTIONIST', 'SYSTEM')),
    reason             varchar(255),
    source_channel     text CHECK (source_channel IN ('SQUAD_PP', 'SHARED_PMS')),
    source_message_id  varchar(64),
    pp_outcome_version bigint,
    occurred_at        timestamptz NOT NULL DEFAULT now(),
    UNIQUE (source_channel, source_message_id)
);
CREATE INDEX booking_status_history_booking ON booking_status_history (booking_id, occurred_at);

-- HTTP-19 (and later HTTP-22) Idempotency-Key per customer and operation.
CREATE TABLE idempotency_record (
    customer_id     uuid NOT NULL,
    operation       varchar(16) NOT NULL CHECK (operation IN ('CREATE_BOOKING', 'CANCEL_BOOKING')),
    idempotency_key varchar(80) NOT NULL,
    booking_id      uuid REFERENCES booking_order (booking_id),
    request_hash    char(64) NOT NULL,
    response_status smallint,
    response_body   jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz NOT NULL,
    PRIMARY KEY (customer_id, operation, idempotency_key)
);

-- Every logical request CP sends to the partner portal. PP-08 is sent live through the shared
-- request/reply client; PP-10 is queued in the cp-messaging outbox in the same transaction.
CREATE TABLE partner_request (
    correlation_id   uuid PRIMARY KEY,
    request_type     varchar(16) NOT NULL CHECK (request_type IN ('QUOTE_AND_HOLD', 'RELEASE_HOLD',
                         'CREATE_BOOKING', 'LOOKUP_BOOKING', 'CANCEL_BOOKING')),
    quote_request_id uuid REFERENCES booking_quote (quote_request_id),
    booking_id       uuid REFERENCES booking_order (booking_id),
    request_topic    varchar(100) NOT NULL,
    reply_topic      varchar(100) NOT NULL,
    payload          jsonb NOT NULL,
    status           varchar(10) NOT NULL CHECK (status IN ('PENDING', 'SENT', 'REPLIED', 'FAILED')),
    attempt_count    smallint NOT NULL DEFAULT 0,
    last_error       varchar(500),
    next_retry_at    timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    replied_at       timestamptz,
    CHECK (quote_request_id IS NOT NULL OR booking_id IS NOT NULL)
);
CREATE INDEX partner_request_quote ON partner_request (quote_request_id);
CREATE INDEX partner_request_resend ON partner_request (next_retry_at) WHERE status = 'SENT';
