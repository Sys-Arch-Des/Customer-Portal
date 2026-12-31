-- New Machine 5 volumes only. Keep this schema private to the PMS.
\set ON_ERROR_STOP on
BEGIN;
CREATE ROLE pms_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE;
DO $init$
BEGIN
  EXECUTE format('ALTER ROLE pms_app PASSWORD %L',
                 trim(trailing E'\n' from pg_read_file('/run/secrets/db_app')));
END
$init$;

CREATE TABLE platform_registry (
    code text PRIMARY KEY,
    squad text NOT NULL,
    role text NOT NULL CHECK (role IN ('CP','PP','PMS')),
    active boolean NOT NULL DEFAULT false
);
INSERT INTO platform_registry VALUES
  ('pms', '7', 'PMS', true), ('platform-14', '7', 'CP', true),
  ('platform-sq1-pp', '1', 'PP', false), ('platform-sq1-cp', '1', 'CP', false);

CREATE TABLE partner_grant (
    origin text REFERENCES platform_registry,
    source text REFERENCES platform_registry,
    operation text,
    PRIMARY KEY (origin, source, operation),
    CHECK (origin <> source)
);
CREATE TABLE catalog_listing (
    source text REFERENCES platform_registry,
    room_id text,
    publication_version bigint NOT NULL CHECK (publication_version > 0),
    state text NOT NULL CHECK (state IN ('PUBLISHED','WITHDRAWN')),
    entitlement_valid_until timestamptz,
    listing jsonb,
    PRIMARY KEY (source, room_id),
    CHECK (state = 'WITHDRAWN' OR (listing IS NOT NULL AND entitlement_valid_until IS NOT NULL))
);
CREATE TABLE order_route (
    origin text REFERENCES platform_registry,
    order_id text,
    source text NOT NULL REFERENCES platform_registry,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (origin, order_id)
);
CREATE TABLE hop_correlation (
    outbound_id text PRIMARY KEY,
    inbound_id text NOT NULL,
    origin text NOT NULL REFERENCES platform_registry,
    destination text NOT NULL REFERENCES platform_registry,
    attempt smallint NOT NULL CHECK (attempt BETWEEN 1 AND 3),
    created_at timestamptz NOT NULL DEFAULT now(),
    UNIQUE (origin, inbound_id, destination, attempt)
);
CREATE TABLE dedup_record (
    actor text REFERENCES platform_registry,
    operation text,
    business_key text,
    fingerprint text NOT NULL,
    result jsonb,
    created_at timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (actor, operation, business_key)
);
GRANT SELECT ON platform_registry, partner_grant TO pms_app;
GRANT SELECT, INSERT ON order_route, hop_correlation TO pms_app;
GRANT SELECT, INSERT, UPDATE ON catalog_listing, dedup_record TO pms_app;
COMMIT;
