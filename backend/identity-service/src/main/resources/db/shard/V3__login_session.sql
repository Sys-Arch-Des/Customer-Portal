CREATE TABLE login_failure(
    failure_id  BIGINT      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    user_id     UUID        NOT NULL REFERENCES user_account (user_id) ON DELETE CASCADE,
    failed_at   TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX idx_login_failure_user_time ON login_failure (user_id, failed_at);

CREATE TABLE auth_session(
    session_id          UUID        PRIMARY KEY,
    user_id             UUID        NOT NULL REFERENCES user_account (user_id) ON DELETE CASCADE,
    refresh_token_hash  BYTEA       NOT NULL UNIQUE,
    refresh_expires_at  TIMESTAMPTZ NOT NULL,
    revoked_at          TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT now(),
    rotated_at          TIMESTAMPTZ
);

CREATE INDEX idx_auth_session_user ON auth_session (user_id);