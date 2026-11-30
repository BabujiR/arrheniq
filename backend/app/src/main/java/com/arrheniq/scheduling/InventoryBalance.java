package com.arrheniq.scheduling;

import org.jspecify.annotations.Nullable;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The balances of one study, worked out from its ledger (URS-INV-001). Pure: no database. A reversal counts
 * against the kind of entry it undoes, so a reversed pull is no longer "pulled".
 *
 * <p>Units placed = units for testing (the protocol's time points) + reserve (extra units, BR-035). Extra pulls
 * come out of the reserve only (BR-037): reserve available = reserve − extra pulled. Units still needed are the
 * planned units of the time points not pulled yet; a shortfall means the stock left for testing can't cover them
 * (for instance after time points were added to the study).
 *
 * @param remaining    placed − pulled − extra pulled − destroyed (the ledger's sum); placed = pulled + extra pulled
 *                     + destroyed + remaining always holds
 */
public record InventoryBalance(int placed, int pulled, int extraPulled, int destroyed, int remaining,
                               int reserveUnits, int reserveAvailable, int stillNeeded, int shortfall) {

    /** One ledger entry as the balance needs it. */
    public record Line(UUID id, InventoryEntryType type, int quantity, @Nullable UUID reversesEntryId) { }

    /**
     * @param reserveUnits the study's reserve (extra) units
     * @param stillNeeded  units planned for the time points that are still to be pulled
     */
    public static InventoryBalance of(List<Line> ledger, int reserveUnits, int stillNeeded) {
        Map<UUID, InventoryEntryType> typeOf = new HashMap<>();
        ledger.forEach(l -> typeOf.put(l.id(), l.type()));
        int placed = 0;
        int pulled = 0;
        int extra = 0;
        int destroyed = 0;
        int remaining = 0;
        for (Line l : ledger) {
            remaining += l.quantity();
            InventoryEntryType kind = l.type() == InventoryEntryType.REVERSAL && l.reversesEntryId() != null
                    ? typeOf.getOrDefault(l.reversesEntryId(), InventoryEntryType.ADJUST)
                    : l.type();
            switch (kind) {
                case PLACE -> placed += l.quantity();
                case PULL -> pulled -= l.quantity();
                case EXTRA_PULL -> extra -= l.quantity();
                case DESTROY -> destroyed -= l.quantity();
                case REVERSAL, ADJUST, TRANSFER_TO_RESERVE -> placed += l.quantity();
            }
        }
        int reserveAvailable = Math.max(0, Math.min(reserveUnits - extra, remaining));
        int forTesting = remaining - reserveAvailable;
        return new InventoryBalance(placed, pulled, extra, destroyed, remaining, reserveUnits, reserveAvailable,
                stillNeeded, Math.max(0, stillNeeded - forTesting));
    }
}
