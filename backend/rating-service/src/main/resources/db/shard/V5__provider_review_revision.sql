-- Existing providers start at revision 0. Keep the row even after the last review is archived.
CREATE TABLE provider_review_revision (
    platform_id text NOT NULL,
    provider_id text NOT NULL,
    revision bigint NOT NULL,
    PRIMARY KEY (platform_id, provider_id)
);

-- Provider identity is fixed for a review. Archive deletes the active row in the same transaction.
CREATE FUNCTION bump_provider_review_revision() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    INSERT INTO provider_review_revision (platform_id, provider_id, revision)
    VALUES (COALESCE(NEW.platform_id, OLD.platform_id), COALESCE(NEW.provider_id, OLD.provider_id), 1)
    ON CONFLICT (platform_id, provider_id)
    DO UPDATE SET revision = provider_review_revision.revision + 1;
    RETURN NULL;
END;
$$;

CREATE TRIGGER review_revision_after_write
    AFTER INSERT OR UPDATE OR DELETE ON review_record
    FOR EACH ROW EXECUTE FUNCTION bump_provider_review_revision();
