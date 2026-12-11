-- cp-messaging (M2-06): transactional outbox and inbox deduplication, created in every DB-owning service.
-- Applied by the library itself with its own history table, flyway_schema_history_cp_messaging, so library
-- versions never collide with a service's own V1, V2 ... in flyway_schema_history.

-- Rows are written in the same transaction as the business change and published by the outbox relay.
-- message_id is the envelope messageId, kept on every relay retry so the consumer's inbox drops duplicates.
-- Rows with the same message_key are published in id order; a failed row waits until next_attempt_at.
CREATE TABLE outbox_event (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id       VARCHAR(128)  NOT NULL UNIQUE,
    topic            VARCHAR(249)  NOT NULL,
    message_key      VARCHAR(255),
    message_type     VARCHAR(128)  NOT NULL,
    envelope         JSONB         NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
    next_attempt_at  TIMESTAMPTZ   NOT NULL DEFAULT now(),
    published_at     TIMESTAMPTZ,
    publish_attempts INTEGER       NOT NULL DEFAULT 0,
    last_error       VARCHAR(1000)
);

CREATE INDEX outbox_event_unpublished_idx ON outbox_event (id) WHERE published_at IS NULL;

-- One row per message a consumer has processed. The insert commits with the handler's changes, so a
-- redelivered message (same messageId) is skipped and a failed handler leaves no row behind.
CREATE TABLE inbox_message (
    consumer     VARCHAR(128) NOT NULL,
    message_id   VARCHAR(128) NOT NULL,
    message_type VARCHAR(128) NOT NULL,
    received_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    PRIMARY KEY (consumer, message_id)
);
