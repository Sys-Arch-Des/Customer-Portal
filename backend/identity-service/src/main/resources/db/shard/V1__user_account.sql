CREATE TABLE user_account (
    user_id              UUID        PRIMARY KEY,
    role                 TEXT        NOT NULL DEFAULT 'CUSTOMER' CHECK (role IN ('CUSTOMER', 'ADMIN')),
    email                TEXT        NOT NULL,
    phone_dial_code      TEXT        NOT NULL,
    phone_number         TEXT        NOT NULL,
    country_of_residence CHAR(2)     NOT NULL,
    birthday             DATE        NOT NULL,
    display_name         TEXT,
    avatar_url           TEXT,
    passport_ciphertext  BYTEA,
    password_hash        TEXT,
    auth_provider        TEXT        NOT NULL CHECK (auth_provider IN ('LOCAL', 'GOOGLE')),
    sso_subject          TEXT,
    status               TEXT        NOT NULL CHECK (status IN ('PENDING_ACTIVATION', 'ACTIVE', 'DISABLED')),
    locked_until         TIMESTAMPTZ,
    activated_at         TIMESTAMPTZ,
    version              BIGINT      NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    updated_at           TIMESTAMPTZ NOT NULL DEFAULT now(),
    CONSTRAINT uk_user_account_phone            UNIQUE (phone_dial_code, phone_number),
    CONSTRAINT ck_user_account_local_password   CHECK ((auth_provider = 'LOCAL') = (password_hash IS NOT NULL))
);

CREATE UNIQUE INDEX uk_user_account_email ON user_account (lower(email));

CREATE TABLE account_token(
    token_id    UUID            PRIMARY KEY,
    user_id     UUID            NOT NULL REFERENCES user_account (user_id) ON DELETE CASCADE,
    purpose     TEXT            NOT NULL CHECK (purpose IN ('ACTIVATION')),
    token_hash  BYTEA           NOT NULL UNIQUE,
    expires_at  TIMESTAMPTZ     NOT NULL,
    used_at     TIMESTAMPTZ,
    created_at  TIMESTAMPTZ     NOT NULL DEFAULT now()
);

CREATE INDEX idx_account_token_user ON account_token (user_id, purpose);