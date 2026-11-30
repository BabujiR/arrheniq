package com.arrheniq.scheduling;

import com.arrheniq.kernel.security.RequirePermission;
import com.arrheniq.study.StudyDetails;
import com.arrheniq.study.StudyService;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A study's inventory (URS-INV-001): balances, units per time point and the ledger. Read-only; recording pulls,
 * extra pulls, reversals and destruction comes with S3.2–S3.4 and writes through {@link InventoryLedger}.
 */
@Service
public class InventoryService {

    private final JdbcClient jdbc;
    private final StudyService studies;
    private final InventoryLedger ledger;

    InventoryService(JdbcClient jdbc, StudyService studies, InventoryLedger ledger) {
        this.jdbc = jdbc;
        this.studies = studies;
        this.ledger = ledger;
    }

    private record Tp(UUID id, String label, LocalDate pullDate, String status, int unitsPlanned) { }

    @RequirePermission("schedule.view")
    @Transactional(readOnly = true)
    public StudyInventory inventory(UUID studyId) {
        StudyDetails study = studies.get(studyId);      // 404 when not visible
        List<StudyInventory.Entry> entries = ledger.entries(studyId);
        List<Tp> tps = jdbc.sql("""
                SELECT id, COALESCE(label, '') AS label, scheduled_date, status, units_planned
                  FROM app.study_timepoint
                 WHERE study_id = ? AND deleted_at IS NULL
                 ORDER BY seq
                """)
            .param(studyId)
            .query((rs, _) -> new Tp(rs.getObject("id", UUID.class), rs.getString("label"),
                    rs.getObject("scheduled_date", LocalDate.class), rs.getString("status"),
                    rs.getInt("units_planned")))
            .list();

        Map<UUID, InventoryEntryType> typeOf = new HashMap<>();
        entries.forEach(e -> typeOf.put(e.id(), e.type()));
        Map<UUID, Integer> pulled = new HashMap<>();
        Map<UUID, Integer> extra = new HashMap<>();
        for (StudyInventory.Entry e : entries) {
            if (e.timepointId() == null) {
                continue;
            }
            InventoryEntryType kind = e.reversesEntryId() == null ? e.type()
                    : typeOf.getOrDefault(e.reversesEntryId(), e.type());
            if (kind == InventoryEntryType.PULL) {
                pulled.merge(e.timepointId(), -e.quantity(), Integer::sum);
            } else if (kind == InventoryEntryType.EXTRA_PULL) {
                extra.merge(e.timepointId(), -e.quantity(), Integer::sum);
            }
        }
        int stillNeeded = tps.stream().filter(t -> t.status().equals("SCHEDULED")).mapToInt(Tp::unitsPlanned).sum();
        InventoryBalance balance = InventoryBalance.of(entries.stream()
                .map(e -> new InventoryBalance.Line(e.id(), e.type(), e.quantity(), e.reversesEntryId()))
                .toList(), study.reserveUnits(), stillNeeded);
        List<StudyInventory.TimepointUnits> units = tps.stream()
                .map(t -> new StudyInventory.TimepointUnits(t.id(), t.label(), t.pullDate(), t.status(),
                        t.unitsPlanned(), pulled.getOrDefault(t.id(), 0), extra.getOrDefault(t.id(), 0)))
                .toList();
        return new StudyInventory(studyId, study.fillUnitCode(), balance, units, entries);
    }
}
