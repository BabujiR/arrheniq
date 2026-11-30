package com.arrheniq.masterdata;

import com.arrheniq.masterdata.SpecComparison.Direction;
import com.arrheniq.masterdata.SpecComparison.Kind;
import com.arrheniq.masterdata.SpecComparison.TestChange;
import com.arrheniq.testsupport.Requirement;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Requirement("URS-MD-005")
class SpecComparisonTest {

    private static SpecTest numeric(String code, @Nullable String lower, @Nullable String upper) {
        return new SpecTest(UUID.nameUUIDFromBytes(code.getBytes()), code, "ACTIVE", 1, code + " test", "NUMERIC", "%", 1,
                1, num(lower), num(upper), null, null, null, true, null, null, null, null);
    }

    private static SpecTest text(String code, String limit) {
        return new SpecTest(UUID.nameUUIDFromBytes(code.getBytes()), code, "ACTIVE", 1, code + " test", "TEXT", null, 1,
                null, null, null, limit, null, null, false, null, null, null, null);
    }

    private static @Nullable BigDecimal num(@Nullable String s) {
        return s == null ? null : new BigDecimal(s);
    }

    private static TestChange only(List<SpecTest> before, List<SpecTest> after) {
        List<TestChange> c = SpecComparison.compare(before, after);
        assertEquals(1, c.size(), c.toString());
        return c.getFirst();
    }

    @Test
    void limitsMovingInwardsTightenAndOutwardsWiden() {
        assertEquals(Direction.TIGHTER, only(List.of(numeric("ASSAY", "95", "105")), List.of(numeric("ASSAY", "97", "103")))
                .direction());
        assertEquals(Direction.WIDER, only(List.of(numeric("ASSAY", "95", "105")), List.of(numeric("ASSAY", "90", "110")))
                .direction());
        assertEquals(Direction.CHANGED, only(List.of(numeric("ASSAY", "95", "105")), List.of(numeric("ASSAY", "97", "110")))
                .direction(), "one limit tighter, the other wider");
    }

    @Test
    void addingALimitTightensAndRemovingOneWidens() {
        TestChange added = only(List.of(numeric("IMP-B", null, null)), List.of(numeric("IMP-B", null, "0.2")));
        assertEquals(Direction.TIGHTER, added.direction());
        assertEquals("upperLimit", added.fields().getFirst().field());
        assertEquals("0.2", added.fields().getFirst().after());
        assertEquals(Direction.WIDER, only(List.of(numeric("IMP-B", null, "0.5")), List.of(numeric("IMP-B", null, null)))
                .direction());
    }

    @Test
    void sameValuesWrittenDifferentlyAreNoChange() {
        assertTrue(SpecComparison.compare(List.of(numeric("IMP-B", null, "0.20")), List.of(numeric("IMP-B", null, "0.2")))
                .isEmpty());
    }

    @Test
    void testsAddedRemovedAndTextLimits() {
        List<TestChange> c = SpecComparison.compare(
                List.of(numeric("ASSAY", "95", "105"), text("APPEAR", "White tablets")),
                List.of(numeric("ASSAY", "95", "105"), text("APPEAR", "White, round tablets"), numeric("KF", null, "3")));
        assertEquals(2, c.size(), c.toString());
        assertEquals(Kind.CHANGED, c.get(0).kind());
        assertEquals(Direction.CHANGED, c.get(0).direction(), "a different text limit");
        assertEquals(Kind.ADDED, c.get(1).kind());
        TestChange removed = only(List.of(numeric("KF", null, "3")), List.of());
        assertEquals(Kind.REMOVED, removed.kind());
        assertEquals(Direction.WIDER, removed.direction());
    }
}
