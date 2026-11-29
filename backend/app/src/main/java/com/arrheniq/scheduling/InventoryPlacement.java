package com.arrheniq.scheduling;

import com.arrheniq.kernel.audit.AuditActor;
import com.arrheniq.kernel.audit.AuditEventDraft;
import com.arrheniq.kernel.audit.AuditService;
import com.arrheniq.kernel.audit.FieldChange;
import com.arrheniq.kernel.security.CurrentUser;
import com.arrheniq.kernel.security.CurrentUserHolder;
import com.arrheniq.study.StudyApproved;
import org.jspecify.annotations.Nullable;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;

/**
 * Places a study's units in the ledger when it is approved (URS-INV-001), in the approving transaction: one PLACE
 * entry of units for testing + reserve units, dated the on-stability date. eSTAR kept these as study totals
 * (TOTAL_VALUE, EXTRA_VALUE, BR-035); here they are the first ledger entry, so every later movement adds up.
 */
@Component
class InventoryPlacement {

    private final JdbcClient jdbc;
    private final InventoryLedger ledger;
    private final AuditService audit;

    InventoryPlacement(JdbcClient jdbc, InventoryLedger ledger, AuditService audit) {
        this.jdbc = jdbc;
        this.ledger = ledger;
        this.audit = audit;
    }

    private record Units(int forTesting, int reserve, @Nullable String fillUnit) { }

    @EventListener
    void on(StudyApproved study) {
        Units units = jdbc.sql("SELECT units_placed, reserve_units, fill_unit_code FROM app.study WHERE id = ?")
                .param(study.studyId())
                .query((rs, _) -> new Units(rs.getInt("units_placed"), rs.getInt("reserve_units"),
                        rs.getString("fill_unit_code")))
                .single();
        int total = units.forTesting() + units.reserve();
        if (total == 0) {
            return;     // a protocol without units: nothing to place
        }
        ledger.lock(study.studyId());
        LocalDate placedOn = study.onStabilityDate();
        ledger.append(new InventoryLedger.NewEntry(study.studyId(), null, InventoryEntryType.PLACE, total, placedOn,
                null, null, null, units.forTesting() + " for testing + " + units.reserve() + " reserve", null, null));
        CurrentUser me = CurrentUserHolder.require();
        audit.record(new AuditActor(me.userId(), me.displayName(), AuditActor.Type.USER),
                new AuditEventDraft("INVENTORY_PLACE", "STUDY", study.studyId(), null, study.studyCode(),
                        study.siteId(), List.of(new FieldChange("inventory.placed", null,
                                total + (units.fillUnit() == null ? "" : " " + units.fillUnit()) + " on " + placedOn)),
                        null, null, null));
    }
}
