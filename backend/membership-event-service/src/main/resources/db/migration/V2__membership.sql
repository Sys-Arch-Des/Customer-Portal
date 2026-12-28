CREATE TABLE membership_plan (
    plan_code           varchar(20)     PRIMARY KEY,
    name                varchar(50)     NOT NULL,
    -- Minor units, as on the wire: 10000 = USD 100.00.
    price_minor         bigint          NOT NULL CHECK (price_minor > 0),
    currency            char(3)         NOT NULL,
    duration_months     smallint        NOT NULL CHECK (duration_months > 0),
    is_active           boolean         NOT NULL DEFAULT true
);

INSERT INTO membership_plan (plan_code, name, price_minor, currency, duration_months)
VALUES ('PREMIUM_ANNUAL', 'Premium (1 year)', 10000, 'USD', 12);

-- One row per purchase. subscription_id is purchaseId in HTTP-10 and purposeRefId in Payment's events.
-- A customer without an ACTIVE row whose period contains "now" is Standard.
CREATE TABLE membership_subscription (
    subscription_id     uuid            PRIMARY KEY,
    -- Logical reference to Identity.
    customer_id         uuid            NOT NULL,
    plan_code           varchar(20)     NOT NULL REFERENCES membership_plan (plan_code),
    -- The price agreed at purchase, so a later plan change never alters it.
    amount_minor        bigint          NOT NULL CHECK (amount_minor > 0),
    currency            char(3)         NOT NULL,
    -- PENDING: bought but not paid. A failed or abandoned payment leaves it here, with no benefit.
    status              varchar(16)     NOT NULL CHECK (status IN ('PENDING', 'ACTIVE', 'EXPIRED')),
    -- Logical reference to Payment: the verified winning payment.
    payment_id          uuid            UNIQUE,
    period_start        timestamptz,
    period_end          timestamptz,
    expired_at          timestamptz,
    created_at          timestamptz     NOT NULL DEFAULT now(),
    updated_at          timestamptz     NOT NULL DEFAULT now(),
    -- Only a paid row has a payment and a period.
    CHECK ((status = 'PENDING') = (payment_id IS NULL)),
    CHECK ((status = 'PENDING') = (period_start IS NULL)),
    CHECK ((status = 'PENDING') = (period_end IS NULL)),
    CHECK (period_end > period_start),
    CHECK ((status = 'EXPIRED') = (expired_at IS NOT NULL))
);

-- At most one open purchase and one active subscription per customer, also when requests race.
CREATE UNIQUE INDEX membership_one_pending ON membership_subscription (customer_id) WHERE status = 'PENDING';
CREATE UNIQUE INDEX membership_one_active ON membership_subscription (customer_id) WHERE status = 'ACTIVE';

-- The expiry job reads active subscriptions whose period has ended.
CREATE INDEX membership_due_expiry ON membership_subscription (period_end) WHERE status = 'ACTIVE';