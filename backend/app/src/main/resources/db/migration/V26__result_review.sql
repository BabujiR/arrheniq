-- =============================================================================
-- V26: review and approval of results (S4.5, URS-REV-001..005; eSTAR BR-043, BR-044, BR-045)
--
-- Submitted results are reviewed per time point, all or selected tests, with e-signatures on the time point
-- (audit.e_signature, record type STUDY_TIMEPOINT): level 1 (REVIEWED) then final (APPROVED) when
-- approval.results = DOUBLE, final only when SINGLE. Each result records which signature reviewed and approved it.
-- A reviewer can reject results back to the analyst with a reason. Approved results are locked (enforced below,
-- not only by the application); someone with result.edit_approved reopens one with a reason, and it is reviewed
-- and approved again. eSTAR's shared data-lock password (BR-045) is not carried over.
-- =============================================================================

ALTER TABLE app.test_result
    ADD COLUMN l1_signature_id uuid,
    ADD COLUMN l1_by uuid,
    ADD COLUMN l1_at timestamptz,
    ADD COLUMN approval_signature_id uuid,
    ADD COLUMN approved_by uuid,
    ADD COLUMN rejected_by uuid,
    ADD COLUMN rejected_at timestamptz,
    ADD COLUMN reopen_count int NOT NULL DEFAULT 0 CHECK (reopen_count >= 0),
    ADD COLUMN reopen_reason text,
    ADD CONSTRAINT test_result_l1_check CHECK (
        (l1_at IS NULL) = (l1_by IS NULL) AND (l1_at IS NULL) = (l1_signature_id IS NULL)
        AND (status <> 'L1_APPROVED' OR l1_at IS NOT NULL)),
    ADD CONSTRAINT test_result_approved_check CHECK (
        (approved_at IS NULL) = (approved_by IS NULL) AND (approved_at IS NULL) = (approval_signature_id IS NULL)
        AND (status <> 'APPROVED' OR approved_at IS NOT NULL)
        AND (approved_at IS NULL OR status IN ('APPROVED', 'NOT_TESTED'))),
    ADD CONSTRAINT test_result_rejected_check CHECK (
        status <> 'REJECTED' OR (rejected_at IS NOT NULL AND rejected_by IS NOT NULL AND rejected_reason IS NOT NULL)),
    ADD CONSTRAINT test_result_reopen_check CHECK (reopen_count = 0 OR reopen_reason IS NOT NULL);

-- a rejected "not tested" has no value: REJECTED joins the statuses that need no reportable value
ALTER TABLE app.test_result DROP CONSTRAINT test_result_submitted_check;
ALTER TABLE app.test_result ADD CONSTRAINT test_result_submitted_check CHECK (
    status IN ('PLANNED', 'IN_PROGRESS', 'CANCELLED', 'NOT_TESTED', 'REJECTED')
    OR (analyst_user_id IS NOT NULL AND test_date IS NOT NULL AND submitted_at IS NOT NULL
        AND (reportable_numeric IS NOT NULL OR reportable_qualifier IS NOT NULL OR reportable_text IS NOT NULL)));

-- URS-REV-003: an approved result and its replicates can't change; reopening clears approved_at first
CREATE FUNCTION app.test_result_locked() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF OLD.approved_at IS NOT NULL AND NEW.approved_at IS NOT NULL
       AND (NEW.status, NEW.reportable_numeric, NEW.reportable_qualifier, NEW.reportable_text,
            NEW.reportable_display, NEW.analyst_user_id, NEW.test_date, NEW.reference, NEW.not_tested_reason,
            NEW.mixed, NEW.deleted_at)
           IS DISTINCT FROM
           (OLD.status, OLD.reportable_numeric, OLD.reportable_qualifier, OLD.reportable_text,
            OLD.reportable_display, OLD.analyst_user_id, OLD.test_date, OLD.reference, OLD.not_tested_reason,
            OLD.mixed, OLD.deleted_at) THEN
        RAISE EXCEPTION 'ARQ-RES-001: result % is approved and locked; reopen it first', OLD.id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER test_result_locked BEFORE UPDATE ON app.test_result
    FOR EACH ROW EXECUTE FUNCTION app.test_result_locked();

CREATE FUNCTION app.result_replicate_locked() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF EXISTS (SELECT 1 FROM app.test_result r
                WHERE r.tenant_id = NEW.tenant_id AND r.id = NEW.test_result_id AND r.approved_at IS NOT NULL) THEN
        RAISE EXCEPTION 'ARQ-RES-002: the replicates of approved result % are locked', NEW.test_result_id
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER result_replicate_locked BEFORE INSERT OR UPDATE ON app.result_replicate
    FOR EACH ROW EXECUTE FUNCTION app.result_replicate_locked();

COMMENT ON COLUMN app.test_result.l1_signature_id IS 'the level-1 review signature (audit.e_signature on the time point)';
COMMENT ON COLUMN app.test_result.approval_signature_id IS 'the final approval signature (audit.e_signature on the time point)';
COMMENT ON COLUMN app.test_result.reopen_reason IS 'why an approved result was last reopened (result.edit_approved)';
