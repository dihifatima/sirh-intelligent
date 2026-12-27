-- Historical runs intentionally retain NULL: their reason breakdown was not recorded.
ALTER TABLE enrichment_runs
    ADD COLUMN missing_identity_profiles INTEGER CHECK (missing_identity_profiles >= 0),
    ADD COLUMN missing_email_profiles INTEGER CHECK (missing_email_profiles >= 0),
    ADD COLUMN invalid_profiles INTEGER CHECK (invalid_profiles >= 0),
    ADD COLUMN failed_profiles INTEGER CHECK (failed_profiles >= 0),
    ADD COLUMN not_processed_profiles INTEGER CHECK (not_processed_profiles >= 0);
