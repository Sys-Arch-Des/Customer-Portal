-- V3 locators have only the shard number. Do not guess a provider from a shared
-- shard. Shard V4 fills both fields from active reviews after directory startup.
ALTER TABLE review_locator
    ADD COLUMN platform_code text,
    ADD COLUMN pp_provider_id text,
    ADD CONSTRAINT fk_locator_provider_route
        FOREIGN KEY (platform_code, pp_provider_id)
        REFERENCES provider_review_shard (platform_id, provider_id) MATCH FULL;

CREATE INDEX locator_provider_route ON review_locator (platform_code, pp_provider_id);
