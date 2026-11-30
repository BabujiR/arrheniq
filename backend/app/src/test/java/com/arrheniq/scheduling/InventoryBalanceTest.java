package com.arrheniq.scheduling;

import com.arrheniq.testsupport.Requirement;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static com.arrheniq.scheduling.InventoryEntryType.DESTROY;
import static com.arrheniq.scheduling.InventoryEntryType.EXTRA_PULL;
import static com.arrheniq.scheduling.InventoryEntryType.PLACE;
import static com.arrheniq.scheduling.InventoryEntryType.PULL;
import static com.arrheniq.scheduling.InventoryEntryType.REVERSAL;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** URS-INV-001: balances from the ledger; placed = pulled + extra pulled + destroyed + remaining. */
@Requirement("URS-INV-001")
class InventoryBalanceTest {

    private final List<InventoryBalance.Line> ledger = new ArrayList<>();

    private UUID add(InventoryEntryType type, int quantity, @Nullable UUID reverses) {
        UUID id = UUID.randomUUID();
        ledger.add(new InventoryBalance.Line(id, type, quantity, reverses));
        return id;
    }

    private static void assertAddsUp(InventoryBalance b) {
        assertEquals(b.placed(), b.pulled() + b.extraPulled() + b.destroyed() + b.remaining(), b.toString());
    }

    @Test
    void anEmptyLedgerHasNothing() {
        InventoryBalance b = InventoryBalance.of(ledger, 6, 25);
        assertEquals(new InventoryBalance(0, 0, 0, 0, 0, 6, 0, 25, 25), b);
    }

    @Test
    void placedUnitsAreTestingPlusReserve() {
        add(PLACE, 31, null);
        InventoryBalance b = InventoryBalance.of(ledger, 6, 25);
        assertEquals(new InventoryBalance(31, 0, 0, 0, 31, 6, 6, 25, 0), b);
        assertAddsUp(b);
    }

    @Test
    void pullsExtraPullsAndDestructionComeOff() {
        add(PLACE, 31, null);
        add(PULL, -4, null);
        add(EXTRA_PULL, -2, null);
        add(DESTROY, -1, null);
        InventoryBalance b = InventoryBalance.of(ledger, 6, 21);
        assertEquals(4, b.pulled());
        assertEquals(2, b.extraPulled());
        assertEquals(1, b.destroyed());
        assertEquals(24, b.remaining());
        assertEquals(4, b.reserveAvailable(), "extra pulls come out of the reserve (BR-037)");
        assertEquals(1, b.shortfall(), "20 left for testing, 21 still needed");
        assertAddsUp(b);
    }

    @Test
    void aReversalCountsAgainstWhatItUndoes() {
        add(PLACE, 11, null);
        UUID pull = add(PULL, -3, null);
        UUID extra = add(EXTRA_PULL, -2, null);
        add(REVERSAL, 3, pull);
        add(REVERSAL, 2, extra);
        InventoryBalance b = InventoryBalance.of(ledger, 4, 7);
        assertEquals(new InventoryBalance(11, 0, 0, 0, 11, 4, 4, 7, 0), b);
        assertAddsUp(b);
    }

    @Test
    void theReserveNeverExceedsWhatIsLeft() {
        add(PLACE, 10, null);
        add(PULL, -8, null);
        InventoryBalance b = InventoryBalance.of(ledger, 4, 0);
        assertEquals(2, b.reserveAvailable());
        assertAddsUp(b);
    }
}
