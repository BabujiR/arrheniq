-- =============================================================================
-- V19: recording a pull (S3.2, URS-INV-002, URS-SCH-007)
--
-- A pull moves a time point from SCHEDULED to PULLED with the date pulled (site calendar date), when it was
-- recorded and by whom, and writes a PULL entry to the inventory ledger in the same transaction. A pull outside
-- its window is flagged EARLY or LATE and needs a comment (on the ledger entry and in the audit trail).
-- =============================================================================

ALTER TABLE app.study_timepoint
    ADD COLUMN pulled_out_of_window text CHECK (pulled_out_of_window IN ('EARLY', 'LATE')),
    ADD CONSTRAINT study_timepoint_pulled_check CHECK (
        status IN ('SCHEDULED', 'CANCELLED', 'TERMINATED')
        OR (pulled_on IS NOT NULL AND pulled_at IS NOT NULL AND pulled_by IS NOT NULL)),
    ADD CONSTRAINT study_timepoint_out_of_window_check CHECK (
        pulled_out_of_window IS NULL OR pulled_on IS NOT NULL);

COMMENT ON COLUMN app.study_timepoint.pulled_out_of_window IS
    'EARLY or LATE when pulled_on is outside the pull window (not for back-entered pulls); the reason is on the PULL ledger entry';
