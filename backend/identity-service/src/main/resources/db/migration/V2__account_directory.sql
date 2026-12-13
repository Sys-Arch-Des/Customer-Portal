CREATE TABLE account_shard (
    shard_id        SMALLINT        PRIMARY KEY,
    shard_name      TEXT            NOT NULL UNIQUE,
    dsn_secret_ref  TEXT            NOT NULL,
    shard_status    TEXT            NOT NULL DEFAULT 'ACTIVE' CHECK (shard_status IN ('ACTIVE', 'INACTIVE','MIGRATING')),
    created_at      TIMESTAMPTZ     NOT NULL DEFAULT now()
);

CREATE TABLE country (
    country_code        CHAR(2)         PRIMARY KEY,
    country_name        TEXT            NOT NULL,
    dialing_code        TEXT            NOT NULL,
    account_shard_id    SMALLINT        NOT NULL REFERENCES account_shard(shard_id),
    created_at          TIMESTAMPTZ     NOT NULL DEFAULT now()
);

CREATE TABLE account_directory (
    user_id          UUID            PRIMARY KEY,
    email_normalized TEXT            NOT NULL,
    phone_e164       TEXT            NOT NULL,
    shard_id         SMALLINT        NOT NULL REFERENCES account_shard(shard_id),
    sso_provider     TEXT            CHECK (sso_provider IN ('GOOGLE')),
    sso_subject      TEXT,
    routing_state    TEXT            NOT NULL CHECK (routing_state IN ('PENDING', 'ACTIVE', 'MIGRATING')),
    created_at       TIMESTAMPTZ     NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ     NOT NULL DEFAULT now(),
    CONSTRAINT uk_account_directory_email   UNIQUE (email_normalized),
    CONSTRAINT uk_account_directory_phone   UNIQUE (phone_e164),
    CONSTRAINT uk_account_directory_sso     UNIQUE (sso_provider, sso_subject)
);

INSERT INTO account_shard (shard_id, shard_name, dsn_secret_ref) VALUES
    (1, 'identity-shard-vn', 'IDENTITY_SHARD_1_DSN'),
    (2, 'identity-shard-th', 'IDENTITY_SHARD_2_DSN');

INSERT INTO country (country_code, country_name, dialing_code, account_shard_id) VALUES
    ('VN', 'Vietnam', '+84', 1),
    ('TH', 'Thailand', '+66', 2);