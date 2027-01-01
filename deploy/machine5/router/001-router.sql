-- Additive migration. No changes to the six contract tables or platform grants.
BEGIN;
CREATE TABLE IF NOT EXISTS router_pending (
    origin text NOT NULL REFERENCES platform_registry,
    correlation text NOT NULL,
    attempt smallint NOT NULL CHECK (attempt BETWEEN 1 AND 3),
    context jsonb NOT NULL,
    deadline timestamptz NOT NULL,
    PRIMARY KEY (origin, correlation, attempt)
);
CREATE INDEX IF NOT EXISTS router_due ON router_pending(deadline);
CREATE TABLE IF NOT EXISTS router_outbox (
    seq bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    topic text NOT NULL,
    message_key text NOT NULL,
    envelope jsonb NOT NULL
);
CREATE TABLE IF NOT EXISTS router_quarantine (
    seq bigint PRIMARY KEY,
    topic text NOT NULL,
    message_key text NOT NULL,
    envelope jsonb NOT NULL,
    reason text NOT NULL,
    failed_at timestamptz NOT NULL DEFAULT now()
);
GRANT INSERT ON router_quarantine TO pms_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON router_pending TO pms_app;
GRANT SELECT, INSERT, DELETE ON router_outbox TO pms_app;
COMMIT;
