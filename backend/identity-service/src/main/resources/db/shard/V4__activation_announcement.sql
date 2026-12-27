ALTER TABLE user_account ADD COLUMN activation_announced_at TIMESTAMPTZ;

CREATE INDEX idx_user_account_unannounced ON user_account (created_at)
    WHERE status = 'ACTIVE' AND activation_announced_at IS NULL;