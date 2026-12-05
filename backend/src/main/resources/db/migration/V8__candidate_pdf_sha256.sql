-- Hash the original uploaded bytes, not extracted text. Existing candidates have
-- no recoverable source PDF and therefore keep a null hash.
ALTER TABLE candidates ADD COLUMN pdf_sha256 VARCHAR(64)
    CHECK (pdf_sha256 ~ '^[0-9a-f]{64}$');
CREATE UNIQUE INDEX uq_candidates_pdf_sha256 ON candidates(pdf_sha256)
    WHERE pdf_sha256 IS NOT NULL;
