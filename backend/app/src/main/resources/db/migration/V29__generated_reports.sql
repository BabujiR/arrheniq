-- =============================================================================
-- V29 (S6.1): generated reports are records (URS-RPT-002/005, ADR 0020)
-- 1) A COMPLETED report has its stored document: object key, SHA-256, size, when it was generated. FAILED has the
--    error. SIGNED has its e-signature, who and when.
-- 2) Once COMPLETED, what identifies and proves the document can't change (ARQ-RPT-001): number, report and
--    template version, parameters, title, format, object key, hash, size, generation time. The only change left is
--    the signature (COMPLETED -> SIGNED); a signed report stays signed.
-- =============================================================================
ALTER TABLE app.generated_report
    ADD COLUMN signature_id uuid,
    ADD COLUMN signed_by    uuid,
    ADD COLUMN signed_at    timestamptz;

ALTER TABLE app.generated_report
    ADD CONSTRAINT generated_report_stored CHECK (status NOT IN ('COMPLETED', 'SIGNED')
        OR (object_key IS NOT NULL AND sha256 IS NOT NULL AND size_bytes IS NOT NULL AND generated_at IS NOT NULL)),
    ADD CONSTRAINT generated_report_failed CHECK ((status = 'FAILED') = (error IS NOT NULL)),
    ADD CONSTRAINT generated_report_signed CHECK ((status = 'SIGNED')
        = (signature_id IS NOT NULL AND signed_by IS NOT NULL AND signed_at IS NOT NULL));

CREATE INDEX generated_report_recent_idx ON app.generated_report (tenant_id, generated_at DESC);

CREATE FUNCTION app.generated_report_immutable() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF OLD.status IN ('COMPLETED', 'SIGNED')
       AND ((NEW.document_number, NEW.report_code, NEW.report_version, NEW.parameters, NEW.title, NEW.format,
             NEW.object_key, NEW.sha256, NEW.size_bytes, NEW.generated_at, NEW.site_id, NEW.created_by)
            IS DISTINCT FROM
            (OLD.document_number, OLD.report_code, OLD.report_version, OLD.parameters, OLD.title, OLD.format,
             OLD.object_key, OLD.sha256, OLD.size_bytes, OLD.generated_at, OLD.site_id, OLD.created_by)
            OR (OLD.status = 'SIGNED' AND (NEW.status, NEW.signature_id) IS DISTINCT FROM ('SIGNED', OLD.signature_id))
            OR NEW.status NOT IN ('COMPLETED', 'SIGNED')) THEN
        RAISE EXCEPTION 'ARQ-RPT-001: generated report % is immutable', OLD.document_number
            USING ERRCODE = 'check_violation';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER generated_report_immutable BEFORE UPDATE ON app.generated_report
    FOR EACH ROW EXECUTE FUNCTION app.generated_report_immutable();

COMMENT ON COLUMN app.generated_report.object_key IS 'key of the PDF in the write-once document store (ADR 0020)';
COMMENT ON COLUMN app.generated_report.sha256 IS 'SHA-256 of the stored bytes; every download is checked against it';
