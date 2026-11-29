-- =============================================================================
-- V25: results import (S4.4, URS-RES-007)
--
-- An import is uploaded (the file kept as it was, with its SHA-256), validated row by row into a preview
-- (validation_report), then applied by the user who uploaded it, or cancelled. Applying saves the valid rows as
-- drafts through results entry, all or nothing.
-- =============================================================================

ALTER TABLE app.import_job
    ADD COLUMN content bytea,
    ADD COLUMN applied_at timestamptz,
    ADD COLUMN applied_by uuid,
    ADD CONSTRAINT import_job_content_size CHECK (content IS NULL OR octet_length(content) <= 5242880),
    ADD CONSTRAINT import_job_applied CHECK ((status = 'APPLIED') = (applied_at IS NOT NULL AND applied_by IS NOT NULL)),
    ADD CONSTRAINT import_job_counts CHECK (rows_total IS NULL OR rows_valid + rows_rejected = rows_total);

CREATE INDEX import_job_recent_idx ON app.import_job (tenant_id, created_by, created_at DESC);

COMMENT ON COLUMN app.import_job.content IS 'the uploaded file as it was (object_key = ''db''), at most 5 MB';
