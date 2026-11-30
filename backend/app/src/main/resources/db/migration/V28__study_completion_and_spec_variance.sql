-- =============================================================================
-- V28 (S5.6): study completion; OOT variance and replicate limits per specification test
-- 1) A study is COMPLETED, when and by whom, once none of its time points is left to pull or test
--    (StudyCompletion); reopening an approved result puts it back to APPROVED. No study was COMPLETED before:
--    nothing set that status.
-- 2) spec_test.variance_lower_pct / variance_upper_pct and replicate_rule (V4, V24) are now edited in the
--    specification editor: the percentages are a change of more than 0 and at most 100 %.
-- =============================================================================
ALTER TABLE app.study
    ADD COLUMN completed_at timestamptz,
    ADD COLUMN completed_by uuid;
ALTER TABLE app.study
    ADD CONSTRAINT study_completed_when CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL));
COMMENT ON COLUMN app.study.completed_at IS 'When the last time point settled (status COMPLETED); S5.6.';

ALTER TABLE app.spec_test
    ADD CONSTRAINT spec_test_variance_pct CHECK (
        (variance_lower_pct IS NULL OR (variance_lower_pct > 0 AND variance_lower_pct <= 100))
        AND (variance_upper_pct IS NULL OR (variance_upper_pct > 0 AND variance_upper_pct <= 100)));
