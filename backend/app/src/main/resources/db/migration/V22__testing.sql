-- =============================================================================
-- V22: testing of pulled samples (S4.1, URS-RES-001, URS-SCH-007; eSTAR "Cycle Start", BR-048)
--
-- A pulled time point goes into testing (IN_TESTING) on a start date, by someone; it is COMPLETED when all its
-- results are approved (S4.5). Its planned tests are test_result rows (V6), created with the schedule from the
-- protocol's test x time-point matrix and the study's specification.
-- =============================================================================

ALTER TABLE app.study_timepoint
    ADD COLUMN testing_started_by uuid,
    ADD COLUMN testing_completed_by uuid,
    ADD CONSTRAINT study_timepoint_testing_check CHECK (
        status NOT IN ('IN_TESTING', 'COMPLETED') OR (testing_started_on IS NOT NULL AND testing_started_by IS NOT NULL)),
    ADD CONSTRAINT study_timepoint_testing_dates_check CHECK (
        testing_started_on IS NULL OR pulled_on IS NULL OR testing_started_on >= pulled_on);

CREATE INDEX test_result_timepoint_idx ON app.test_result (tenant_id, study_timepoint_id);
