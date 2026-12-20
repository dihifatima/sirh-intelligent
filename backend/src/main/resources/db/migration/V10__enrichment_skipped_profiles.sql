-- Counts profiles the provider returned without a real email and that were not imported.
ALTER TABLE enrichment_runs ADD COLUMN skipped_profiles INTEGER;
