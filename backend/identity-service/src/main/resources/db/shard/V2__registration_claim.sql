CREATE TABLE registration_claim(
    user_id     UUID            PRIMARY KEY,
    claimed_by  TEXT            NOT NULL CHECK(claimed_by IN ('REGISTRATION', 'CLEANUP')),
    claimed_at  TIMESTAMPTZ     NOT NULL DEFAULT now()
);