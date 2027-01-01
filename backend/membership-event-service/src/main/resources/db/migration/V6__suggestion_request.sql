-- PP-07a (M2-44): the request CP sends to PP when a favourite is due. The reply is matched to this row.
CREATE TABLE suggestion_request (
    -- The correlationId of the Kafka request. Every resend keeps it.
    correlation_id  uuid            PRIMARY KEY,
    favorite_id     uuid            NOT NULL REFERENCES event_favorite (favorite_id),
    -- The version of the event that was sent. A reply about an older version is stale.
    event_version   bigint          NOT NULL,
    status          varchar(10)     NOT NULL DEFAULT 'PENDING'
                    CHECK (status IN ('PENDING', 'ANSWERED', 'SKIPPED', 'FAILED')),
    -- How many times the request was sent.
    attempt         integer         NOT NULL DEFAULT 1 CHECK (attempt >= 1),
    -- When to send it again if PP has not answered.
    next_attempt_at timestamptz     NOT NULL,
    -- Why the request was skipped or failed.
    closed_reason   varchar(100),
    closed_at       timestamptz,
    created_at      timestamptz     NOT NULL DEFAULT now(),
    CONSTRAINT suggestion_request_closed_ck CHECK ((status = 'PENDING') = (closed_at IS NULL))
);

-- A favourite waits for at most one reply.
CREATE UNIQUE INDEX suggestion_request_one_pending ON suggestion_request (favorite_id) WHERE status = 'PENDING';
CREATE INDEX suggestion_request_due ON suggestion_request (next_attempt_at) WHERE status = 'PENDING';

-- Favourites that still have to be sent to PP.
CREATE INDEX event_favorite_due ON event_favorite (notify_on)
    WHERE removed_at IS NULL AND notify_status = 'SCHEDULED';