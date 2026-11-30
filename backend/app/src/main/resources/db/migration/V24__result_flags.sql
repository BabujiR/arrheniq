-- =============================================================================
-- V24: OOS, alert and OOT flags (S4.3, URS-RES-005, URS-OOT-001/002/004; eSTAR BR-047, BR-050, BR-051)
--
-- Flags are evaluated by the server whenever a result is saved and stored with it: test_result.oos / alert / oot
-- (V6) plus why (flag_reason), the previous time point's value and the % change used for OOT, and an OOS flag per
-- replicate where the specification has replicate limits (spec_test.replicate_rule), and the investigation the
-- result is linked to.
-- =============================================================================

ALTER TABLE app.test_result
    ADD COLUMN flag_reason text,
    ADD COLUMN oot_previous numeric,
    ADD COLUMN oot_change_pct numeric,
    ADD COLUMN investigation_ref text CHECK (investigation_ref IS NULL OR length(investigation_ref) BETWEEN 1 AND 200);

ALTER TABLE app.result_replicate
    ADD COLUMN oos boolean NOT NULL DEFAULT false;

CREATE INDEX test_result_flagged_idx ON app.test_result (tenant_id, study_timepoint_id)
    WHERE oos OR alert OR oot;

COMMENT ON COLUMN app.test_result.investigation_ref IS
    'the OOS / OOT investigation the result is linked to (deviation, CAPA or QMS id), URS-OOT-004';
COMMENT ON COLUMN app.test_result.flag_reason IS 'why the result is OOS / alert / OOT, e.g. "above the upper limit 105.0"';
COMMENT ON COLUMN app.spec_test.replicate_rule IS
    'replicate-level acceptance, e.g. {"lower": 75, "upper": 125} for each replicate (URS-RES-005)';
