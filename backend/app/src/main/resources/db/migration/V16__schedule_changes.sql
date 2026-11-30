-- =============================================================================
-- V16: managing a study's schedule (S2.3; URS-SCH-003/004/007)
-- A time point can be cancelled (kept, never deleted) and carries the reason for its last manual change or
-- cancellation, so the schedule shows it without reading the audit trail (where the full history is).
-- =============================================================================
ALTER TABLE app.study_timepoint DROP CONSTRAINT study_timepoint_status_check;
ALTER TABLE app.study_timepoint ADD CONSTRAINT study_timepoint_status_check
    CHECK (status IN ('SCHEDULED', 'PULLED', 'IN_TESTING', 'COMPLETED', 'TERMINATED', 'CANCELLED'));

ALTER TABLE app.study_timepoint
    ADD COLUMN status_reason text;
COMMENT ON COLUMN app.study_timepoint.status_reason IS
    'Reason for the last manual pull-date change or the cancellation (also in the audit trail).';

-- the due/overdue lists read SCHEDULED time points by date per study
CREATE INDEX study_timepoint_study_idx ON app.study_timepoint (tenant_id, study_id) WHERE deleted_at IS NULL;
