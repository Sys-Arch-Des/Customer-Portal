-- M2-22 review P2: what an interrupted shard move needs to finish or undo it (CP-PROFILE-U02).
-- Set by beginMigration, cleared when the move finishes or is undone.
ALTER TABLE account_directory
    ADD COLUMN migration_target_shard   SMALLINT REFERENCES account_shard (shard_id),
    ADD COLUMN migration_old_phone      TEXT,
    ADD COLUMN migration_started_at     TIMESTAMPTZ;