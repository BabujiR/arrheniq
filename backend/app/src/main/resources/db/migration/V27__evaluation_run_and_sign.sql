-- =============================================================================
-- V27: statistical evaluations run from the app and signed (S5.5, URS-EVA-001..006, URS-EVA-010)
--
-- An evaluation is one call of the statistics engine on approved results: what was evaluated (product, test,
-- storage condition, studies in app.evaluation_study), the immutable input snapshot and its SHA-256, the algorithm
-- and version, the output and its SHA-256, or the engine's explicit errors (FAILED). A statistician or QA signs
-- it (SIGNED); signing never changes the input or output.
-- =============================================================================

ALTER TABLE app.evaluation
    ADD COLUMN product_id uuid,
    ADD COLUMN test_method_id uuid,
    ADD COLUMN condition_code text,
    ADD COLUMN signature_id uuid,
    ADD COLUMN signed_by uuid,
    ADD COLUMN signed_at timestamptz,
    ADD CONSTRAINT evaluation_outcome_check CHECK (
        (status = 'FAILED') = (error IS NOT NULL)
        AND (status = 'FAILED' OR (output IS NOT NULL AND output_hash IS NOT NULL))),
    ADD CONSTRAINT evaluation_signed_check CHECK (
        (status = 'SIGNED') = (signature_id IS NOT NULL AND signed_by IS NOT NULL AND signed_at IS NOT NULL));

CREATE INDEX evaluation_recent_idx ON app.evaluation (tenant_id, created_at DESC);

-- input and output never change once stored (URS-EVA-005)
CREATE FUNCTION app.evaluation_immutable() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF (NEW.input_snapshot, NEW.input_hash, NEW.output, NEW.output_hash, NEW.algorithm_id, NEW.algorithm_version,
        NEW.parity_mode, NEW.error)
       IS DISTINCT FROM
       (OLD.input_snapshot, OLD.input_hash, OLD.output, OLD.output_hash, OLD.algorithm_id, OLD.algorithm_version,
        OLD.parity_mode, OLD.error) THEN
        RAISE EXCEPTION 'ARQ-EVA-001: evaluation % is immutable', OLD.id USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER evaluation_immutable BEFORE UPDATE ON app.evaluation
    FOR EACH ROW EXECUTE FUNCTION app.evaluation_immutable();

COMMENT ON COLUMN app.evaluation.condition_code IS 'the storage condition of the evaluated studies (e.g. 25C60RH)';
