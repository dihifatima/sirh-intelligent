ALTER TABLE candidates ADD COLUMN job_id UUID;
CREATE UNIQUE INDEX uq_candidates_job_id ON candidates(job_id);
