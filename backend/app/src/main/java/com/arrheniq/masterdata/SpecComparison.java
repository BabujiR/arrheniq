package com.arrheniq.masterdata;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Compares two specification versions test by test (URS-MD-005): which tests are added or removed and how each
 * limit moves. A lower limit that goes up, or an upper limit that goes down, is TIGHTER (more results can fail);
 * the opposite is WIDER; adding a limit is tighter, removing one wider. Text limits, units, decimals and
 * replicates are CHANGED. A smaller OOT variance % flags more results: TIGHTER; replicate limits move like limits. Pure: no database, no clock.
 */
public final class SpecComparison {

    public enum Direction { TIGHTER, WIDER, CHANGED }

    public enum Kind { ADDED, REMOVED, CHANGED }

    /** One field of one test that differs. Values are shown as stored ({@code null} = no limit). */
    public record FieldChange(String field, @Nullable String before, @Nullable String after, Direction direction) { }

    /** One test that differs; {@code direction} sums up its limit changes (CHANGED when they go both ways). */
    public record TestChange(String testCode, String testName, Kind kind, Direction direction,
                             List<FieldChange> fields) { }

    private SpecComparison() { }

    public static List<TestChange> compare(List<SpecTest> before, List<SpecTest> after) {
        Map<String, SpecTest> old = new LinkedHashMap<>();
        before.forEach(t -> old.put(t.testCode(), t));
        List<TestChange> out = new ArrayList<>();
        for (SpecTest a : after) {
            SpecTest b = old.remove(a.testCode());
            if (b == null) {
                out.add(new TestChange(a.testCode(), a.displayName(), Kind.ADDED, Direction.TIGHTER, List.of()));
                continue;
            }
            List<FieldChange> fields = fields(b, a);
            if (!fields.isEmpty()) {
                out.add(new TestChange(a.testCode(), a.displayName(), Kind.CHANGED, overall(fields), fields));
            }
        }
        old.values().forEach(b -> out.add(new TestChange(b.testCode(), b.displayName(), Kind.REMOVED, Direction.WIDER,
                List.of())));
        return out;
    }

    static List<FieldChange> fields(SpecTest b, SpecTest a) {
        List<FieldChange> f = new ArrayList<>();
        lower(f, "lowerLimit", b.lowerLimit(), a.lowerLimit());
        upper(f, "upperLimit", b.upperLimit(), a.upperLimit());
        if (!Objects.equals(b.textLimit(), a.textLimit())) {
            f.add(new FieldChange("textLimit", b.textLimit(), a.textLimit(), Direction.CHANGED));
        }
        lower(f, "alertLower", b.alertLower(), a.alertLower());
        upper(f, "alertUpper", b.alertUpper(), a.alertUpper());
        other(f, "unitCode", b.unitCode(), a.unitCode());
        other(f, "decimals", str(b.decimals()), str(a.decimals()));
        other(f, "replicates", String.valueOf(b.replicates()), String.valueOf(a.replicates()));
        other(f, "resultsFormat", b.resultsFormat(), a.resultsFormat());
        upper(f, "varianceLowerPct", b.varianceLowerPct(), a.varianceLowerPct());
        upper(f, "varianceUpperPct", b.varianceUpperPct(), a.varianceUpperPct());
        lower(f, "replicateLower", b.replicateLower(), a.replicateLower());
        upper(f, "replicateUpper", b.replicateUpper(), a.replicateUpper());
        return f;
    }

    /** A lower limit: raising it (or adding one) tightens. */
    private static void lower(List<FieldChange> f, String field, @Nullable BigDecimal b, @Nullable BigDecimal a) {
        if (same(b, a)) {
            return;
        }
        boolean tighter = b == null || (a != null && a.compareTo(b) > 0);
        f.add(new FieldChange(field, plain(b), plain(a), tighter ? Direction.TIGHTER : Direction.WIDER));
    }

    /** An upper limit: lowering it (or adding one) tightens. */
    private static void upper(List<FieldChange> f, String field, @Nullable BigDecimal b, @Nullable BigDecimal a) {
        if (same(b, a)) {
            return;
        }
        boolean tighter = b == null || (a != null && a.compareTo(b) < 0);
        f.add(new FieldChange(field, plain(b), plain(a), tighter ? Direction.TIGHTER : Direction.WIDER));
    }

    private static void other(List<FieldChange> f, String field, @Nullable String b, @Nullable String a) {
        if (!Objects.equals(b, a)) {
            f.add(new FieldChange(field, b, a, Direction.CHANGED));
        }
    }

    /** The test's limits (not the alert limits) decide; mixed or only non-limit changes give CHANGED. */
    private static Direction overall(List<FieldChange> fields) {
        boolean tighter = false;
        boolean wider = false;
        for (FieldChange c : fields) {
            if (c.field().equals("lowerLimit") || c.field().equals("upperLimit")) {
                tighter |= c.direction() == Direction.TIGHTER;
                wider |= c.direction() == Direction.WIDER;
            }
        }
        if (tighter == wider) {
            return Direction.CHANGED;
        }
        return tighter ? Direction.TIGHTER : Direction.WIDER;
    }

    private static boolean same(@Nullable BigDecimal b, @Nullable BigDecimal a) {
        return b == null ? a == null : a != null && b.compareTo(a) == 0;
    }

    private static @Nullable String plain(@Nullable BigDecimal v) {
        return v == null ? null : v.stripTrailingZeros().toPlainString();
    }

    private static @Nullable String str(@Nullable Integer v) {
        return v == null ? null : v.toString();
    }
}
