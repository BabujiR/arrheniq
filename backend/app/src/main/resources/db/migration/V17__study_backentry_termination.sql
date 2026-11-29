-- =============================================================================
-- V17: back-entry attestation and termination (S2.4; URS-STU-007/009)
-- The back-entry attestation records why a study that has already started is entered late (who and when are in
-- back_entry_attested_by/_at, V5). Termination records when and by whom; the reason is terminated_reason (V5).
-- =============================================================================
ALTER TABLE app.study
    ADD COLUMN back_entry_reason text,
    ADD COLUMN terminated_at     timestamptz,
    ADD COLUMN terminated_by     uuid;
COMMENT ON COLUMN app.study.back_entry_reason IS
    'Attestation text: why the study is entered after it started (URS-STU-007); part of the signed content.';

ALTER TABLE app.study ADD CONSTRAINT study_terminated_check
    CHECK (status <> 'TERMINATED' OR (terminated_at IS NOT NULL AND terminated_reason IS NOT NULL));
