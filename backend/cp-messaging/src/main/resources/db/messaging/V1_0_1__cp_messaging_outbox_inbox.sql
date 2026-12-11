-- cp-messaging (M2-06): transactional outbox and inbox deduplication, created in every DB-owning service.
-- Services add classpath:db/messaging to spring.flyway.locations. Version 1.0.1 sits between a service's
-- V1 baseline and its own V2+ migrations.

-- Rows are written in the same transaction as the business change and published by the outbox relay.
-- message_id is the envelope messageId, kept on every relay retry so the consumer's inbox drops duplicates.
CREATE TABLE outbox_event (
    id               BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id       VARCHAR(128)  NOT NULL UNIQUE,
    topic            VARCHAR(249)  NOT NULL,
    message_key      VARCHAR(255),
    message_type     VARCHAR(128)  NOT NULL,
    envelope         JSONB         NOT NULL,
    created_at       TIMESTAMPTZ   NOT NULL DEFAULT now(),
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
