package com.arrheniq.masterdata;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * A test of a specification version with its product-specific limits (URS-MD-003).
 *
 * @param testCode   code of the library test (shown and used as the key in the audit trail)
 * @param testStatus ACTIVE or RETIRED in the library (a retired test stays in versions that already had it)
 * @param varianceLowerPct OOT when a result falls by at least this % against the previous time point (none: the
 *                         library test's default)
 * @param varianceUpperPct OOT when a result rises by at least this %
 * @param replicateLower   each replicate must be at least this (replicate limits, e.g. dissolution units)
 * @param replicateUpper   each replicate must be at most this
 */
public record SpecTest(UUID testMethodId, String testCode, String testStatus, int sortOrder, String displayName,
                       String resultsFormat, @Nullable String unitCode, int replicates, @Nullable Integer decimals,
                       @Nullable BigDecimal lowerLimit, @Nullable BigDecimal upperLimit, @Nullable String textLimit,
                       @Nullable BigDecimal alertLower, @Nullable BigDecimal alertUpper, boolean trendable,
                       @Nullable BigDecimal varianceLowerPct, @Nullable BigDecimal varianceUpperPct,
                       @Nullable BigDecimal replicateLower, @Nullable BigDecimal replicateUpper) {

    /** Business fields keyed {@code test.<CODE>.<field>}: compared for the audit trail and hashed for signatures. */
    void putContent(Map<String, @Nullable Object> m) {
        String p = "test." + testCode + ".";
        m.put(p + "sortOrder", (long) sortOrder);
        m.put(p + "displayName", displayName);
        m.put(p + "resultsFormat", resultsFormat);
        m.put(p + "unitCode", unitCode);
        m.put(p + "replicates", (long) replicates);
        m.put(p + "decimals", decimals == null ? null : (long) decimals);
        m.put(p + "lowerLimit", lowerLimit);
        m.put(p + "upperLimit", upperLimit);
        m.put(p + "textLimit", textLimit);
        m.put(p + "alertLower", alertLower);
        m.put(p + "alertUpper", alertUpper);
        m.put(p + "trendable", trendable);
        // added in S5.6: only when set, so the content (and signatures) of versions without them are unchanged
        putIfSet(m, p + "varianceLowerPct", varianceLowerPct);
        putIfSet(m, p + "varianceUpperPct", varianceUpperPct);
        putIfSet(m, p + "replicateLower", replicateLower);
        putIfSet(m, p + "replicateUpper", replicateUpper);
    }

    private static void putIfSet(Map<String, @Nullable Object> m, String key, @Nullable BigDecimal value) {
        if (value != null) {
            m.put(key, value);
        }
    }

    static Map<String, @Nullable Object> content(Iterable<SpecTest> tests) {
        Map<String, @Nullable Object> m = new LinkedHashMap<>();
        tests.forEach(t -> t.putContent(m));
        return m;
    }
}
