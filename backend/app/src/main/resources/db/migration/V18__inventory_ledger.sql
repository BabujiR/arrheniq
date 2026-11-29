-- =============================================================================
-- V18: the inventory ledger is append-only and always balances (S3.1, URS-INV-001)
--
-- app.inventory_entry (V6) records every unit movement of a study: PLACE (+) when the study is approved,
-- PULL / EXTRA_PULL / DESTROY (−), and REVERSAL, which undoes exactly one earlier entry. Entries are never
-- changed or deleted (a mistake is reversed, URS-INV-005); the balance of a study can't go below zero.
-- Replaces eSTAR's UNITS_PULLED / EXTRA_PULLED columns, which "restore inventory" overwrote (BR-039).
-- =============================================================================

-- signs and links that every entry type needs
ALTER TABLE app.inventory_entry
    ADD CONSTRAINT inventory_entry_sign CHECK (
        (entry_type = 'PLACE' AND quantity > 0)
        OR (entry_type IN ('PULL', 'EXTRA_PULL', 'DESTROY') AND quantity < 0)
        OR (entry_type IN ('REVERSAL', 'ADJUST', 'TRANSFER_TO_RESERVE') AND quantity <> 0)),
    ADD CONSTRAINT inventory_entry_pull_has_timepoint CHECK (
        entry_type NOT IN ('PULL', 'EXTRA_PULL') OR study_timepoint_id IS NOT NULL),
    ADD CONSTRAINT inventory_entry_no_delete CHECK (deleted_at IS NULL);

CREATE INDEX inventory_entry_study_idx ON app.inventory_entry (tenant_id, study_id, created_at);

-- never changed, never deleted
CREATE FUNCTION app.inventory_entry_immutable() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    RAISE EXCEPTION 'ARQ-INV-001: inventory entries are never changed or deleted; record a reversal instead'
        USING ERRCODE = '42501';
END;
$$;

CREATE TRIGGER inventory_entry_immutable
    BEFORE UPDATE OR DELETE ON app.inventory_entry
    FOR EACH ROW EXECUTE FUNCTION app.inventory_entry_immutable();

-- a reversal undoes exactly one earlier entry of the same study, with the opposite quantity
CREATE FUNCTION app.inventory_reversal_check() RETURNS trigger
    LANGUAGE plpgsql AS
$$
DECLARE
    original app.inventory_entry%ROWTYPE;
BEGIN
    IF NEW.reverses_entry_id IS NULL THEN
        RETURN NEW;
    END IF;
    IF NEW.entry_type <> 'REVERSAL' THEN
        RAISE EXCEPTION 'ARQ-INV-003: only a REVERSAL refers to another entry' USING ERRCODE = '23514';
    END IF;
    SELECT * INTO original FROM app.inventory_entry
     WHERE tenant_id = NEW.tenant_id AND id = NEW.reverses_entry_id;
    IF original.id IS NULL OR original.study_id <> NEW.study_id OR original.entry_type = 'REVERSAL'
       OR NEW.quantity <> -original.quantity
       OR NEW.study_timepoint_id IS DISTINCT FROM original.study_timepoint_id THEN
        RAISE EXCEPTION 'ARQ-INV-003: a reversal must undo one entry of the same study and time point, with the opposite quantity'
            USING ERRCODE = '23514';
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER inventory_reversal_check
    BEFORE INSERT ON app.inventory_entry
    FOR EACH ROW EXECUTE FUNCTION app.inventory_reversal_check();

-- the units of a study never go below zero (backstop: the services lock the study row and check first)
CREATE FUNCTION app.inventory_balance_check() RETURNS trigger
    LANGUAGE plpgsql AS
$$
BEGIN
    IF (SELECT COALESCE(SUM(quantity), 0) FROM app.inventory_entry
         WHERE tenant_id = NEW.tenant_id AND study_id = NEW.study_id) < 0 THEN
        RAISE EXCEPTION 'ARQ-INV-002: not enough units left in study %', NEW.study_id USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

CREATE CONSTRAINT TRIGGER inventory_balance_check
    AFTER INSERT ON app.inventory_entry
    FOR EACH ROW EXECUTE FUNCTION app.inventory_balance_check();

COMMENT ON TABLE app.inventory_entry IS
    'Append-only inventory ledger (URS-INV-001..006): PLACE at approval, PULL/EXTRA_PULL/DESTROY out, REVERSAL undoes one entry. Never updated or deleted (V18); the balance per study is never negative.';
