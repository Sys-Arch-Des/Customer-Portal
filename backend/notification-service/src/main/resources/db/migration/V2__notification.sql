CREATE TABLE notification_template (
    template_code       varchar(40)     PRIMARY KEY,
    channel             varchar(8)      NOT NULL CHECK (channel IN ('EMAIL', 'IN_APP')),
    subject_template    varchar(200),
    body_template       text            NOT NULL,
    is_enabled          boolean         NOT NULL DEFAULT true,
    updated_by          uuid,
    updated_at          timestamptz     NOT NULL DEFAULT now(),
    -- Target of the composite foreign key below, so a notification always uses its template's channel.
    UNIQUE (template_code, channel)
);

CREATE TABLE notification (
    notification_id     uuid            PRIMARY KEY,
    customer_id         uuid            NOT NULL,
    template_code       varchar(40)     NOT NULL,
    channel             varchar(8)      NOT NULL,
    source_type         varchar(12)     NOT NULL CHECK (source_type IN ('BOOKING', 'EVENT', 'MEMBERSHIP')),
    source_id           varchar(64)     NOT NULL,
    -- Values for the template placeholders.
    payload             jsonb           NOT NULL DEFAULT '{}'::jsonb,
    -- <template_code>:<source_id>. A repeated outcome cannot create a second notification (contract §8.14).
    dedup_key           varchar(120)    NOT NULL UNIQUE,
    -- IN_APP is SENT once stored: the inbox is the delivery and the STOMP push is only a live hint.
    -- EMAIL starts PENDING and ends SENT or FAILED.
    status              varchar(10)     NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    attempt_count       smallint        NOT NULL DEFAULT 0 CHECK (attempt_count >= 0),
    next_attempt_at     timestamptz,
    failure_reason      varchar(500),
    created_at          timestamptz     NOT NULL DEFAULT now(),
    sent_at             timestamptz,
    read_at             timestamptz,
    FOREIGN KEY (template_code, channel) REFERENCES notification_template (template_code, channel),
    CHECK (channel = 'IN_APP' OR read_at IS NULL),
    CHECK ((status = 'SENT') = (sent_at IS NOT NULL)),
    CHECK ((status = 'PENDING') = (next_attempt_at IS NOT NULL))
);

-- HTTP-14: one customer's inbox, newest first, with a stable order for the cursor.
CREATE INDEX notification_inbox ON notification (customer_id, created_at DESC, notification_id DESC)
    WHERE channel = 'IN_APP';

-- Emails that are due for a first send or a retry.
CREATE INDEX notification_due_email ON notification (next_attempt_at)
    WHERE channel = 'EMAIL' AND status = 'PENDING';

-- Latest booking.status.changed version handled per booking (contract §8.16). Older and repeated ones are skipped.
CREATE TABLE booking_status_seen (
    booking_id              varchar(64)     PRIMARY KEY,
    reservation_version     bigint          NOT NULL
);

INSERT INTO notification_template (template_code, channel, subject_template, body_template) VALUES
    ('BOOKING_CONFIRMED_EMAIL', 'EMAIL',
     'Your RoomScanner booking is confirmed',
     E'Your booking is confirmed.\n\nBooking reference: {{bookingId}}\n{{propertyLine}}Check-in: {{checkIn}}\nCheck-out: {{checkOut}}\nTotal: {{total}}\n'),
    ('BOOKING_CONFIRMED', 'IN_APP',
     'Booking confirmed',
     'Your booking{{atProperty}} from {{checkIn}} to {{checkOut}} is confirmed.'),
    ('BOOKING_CANCELLED', 'IN_APP',
     'Booking cancelled',
     'Your booking{{atProperty}} from {{checkIn}} to {{checkOut}} was cancelled.');