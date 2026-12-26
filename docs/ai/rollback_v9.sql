-- Stop AI V2 writes before taking the deployment rollback steps.
-- Keep all AI V2 records available for inspection and recovery.
BEGIN;
ALTER SCHEMA ai_v2 RENAME TO ai_v2_retained_v9;
COMMIT;
