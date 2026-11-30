-- =============================================================================
-- V20: destruction of units (S3.4, URS-INV-006; eSTAR EA_STUDY_INV_DESTROYED, BR-039a)
--
-- A DESTROY ledger entry names the method and a witness, and links the e-signature of the person who destroyed
-- the units (meaning DESTRUCTION, signed on the study). The witness signs the entry afterwards from their own
-- session (record INVENTORY_ENTRY, meaning WITNESSED). Migrated eSTAR destructions keep what eSTAR had.
-- =============================================================================

ALTER TABLE app.inventory_entry
    ADD COLUMN performer_signature_id uuid,
    ADD CONSTRAINT inventory_entry_destroy_check CHECK (
        entry_type <> 'DESTROY' OR origin <> 'NATIVE'
        OR (method IS NOT NULL AND witness_user_id IS NOT NULL AND performer_signature_id IS NOT NULL)),
    ADD CONSTRAINT inventory_entry_witness_check CHECK (
        witness_user_id IS NULL OR witness_user_id <> performed_by);
-- No foreign key to app.app_user: validating one on an existing table scans it under row-level security, which
-- needs a tenant context that migrations don't have. The service checks the witness is an active site user.

COMMENT ON COLUMN app.inventory_entry.performer_signature_id IS
    'audit.e_signature of the person who destroyed the units (meaning DESTRUCTION); the witness signs record INVENTORY_ENTRY';
