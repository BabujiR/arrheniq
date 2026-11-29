package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * A study's units (URS-INV-001): the balances, units per time point and the ledger, oldest entry first.
 * Nothing in the ledger is ever changed; a mistake is undone by a reversal entry (URS-INV-005).
 */
public record StudyInventory(UUID studyId, @Nullable String fillUnitCode, InventoryBalance balance,
                             List<TimepointUnits> timepoints, List<Entry> entries) {

    /** Units of one time point: planned by the protocol, pulled and extra pulled (net of reversals). */
    public record TimepointUnits(UUID timepointId, String label, LocalDate pullDate, String status, int unitsPlanned,
                                 int unitsPulled, int extraPulled) { }

    /**
     * One ledger entry. {@code quantity} is signed: + into stock, − out of stock. {@code reversedBy} is the
     * reversal that undid this entry, if any.
     */
    public record Entry(UUID id, InventoryEntryType type, int quantity, LocalDate performedOn, String performedBy,
                        @Nullable String witness, @Nullable UUID timepointId, @Nullable String timepointLabel,
                        @Nullable String comment, @Nullable String method, @Nullable String scannedLabel,
                        @Nullable UUID reversesEntryId, @Nullable UUID reversedBy, OffsetDateTime recordedAt) { }
}
