-- =============================================================================
-- V23: results entry (S4.2, URS-RES-002/003/004; eSTAR data entry, BR-040..042, BR-046)
--
-- A result is saved as a draft (IN_PROGRESS) any number of times, then SUBMITTED for review; a test that wasn't
-- performed is NOT_TESTED with a reason. Replicates are result_replicate rows (V6); the server calculates the
-- reportable value. "mixed": some replicates were numbers and some qualified (e.g. <LOQ); the mean uses the numbers
-- only (tenant setting results.qualifier_policy = EXCLUDE_AND_FLAG) and the reviewer sees the flag.
-- =============================================================================

ALTER TABLE app.test_result
    ADD COLUMN mixed boolean NOT NULL DEFAULT false,
    ADD COLUMN not_tested_reason text,
    ADD CONSTRAINT test_result_not_tested_check CHECK (status <> 'NOT_TESTED' OR not_tested_reason IS NOT NULL),
    ADD CONSTRAINT test_result_submitted_check CHECK (
        status IN ('PLANNED', 'IN_PROGRESS', 'CANCELLED', 'NOT_TESTED')
        OR (analyst_user_id IS NOT NULL AND test_date IS NOT NULL AND submitted_at IS NOT NULL
            AND (reportable_numeric IS NOT NULL OR reportable_qualifier IS NOT NULL OR reportable_text IS NOT NULL)));

CREATE INDEX result_replicate_result_idx ON app.result_replicate (tenant_id, test_result_id);
