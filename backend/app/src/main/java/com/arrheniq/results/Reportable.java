package com.arrheniq.results;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The reportable result of one test (URS-RES-003/004), calculated on the server with exact decimal arithmetic:
 * <ul>
 *   <li>numeric test: the mean of the numeric replicates, rounded for display to the specification's decimals
 *       with USP &lt;General Notices 7.20&gt; rounding (half up, i.e. away from zero); the unrounded mean is kept.
 *       Qualified replicates ({@code <LOQ}, {@code ND}, {@code <0.05} …) are left out of the mean and the result
 *       is flagged {@code mixed} (policy EXCLUDE_AND_FLAG); if all replicates are qualified the reportable result
 *       is the qualifier, e.g. "&lt;LOQ". No decimals in the specification: the mean is shown unrounded.</li>
 *   <li>text test: the text, or the distinct texts joined with " / " if the replicates differ.</li>
 * </ul>
 * eSTAR (BR-040) averaged in the browser in binary floating point with "nearest" rounding, so halves such as
 * 1.005 could round down; that is the documented correction (results.mean@1.0.0, docs/delivery/s4.md).
 */
public record Reportable(@Nullable BigDecimal numeric, @Nullable String qualifier, @Nullable String text,
                         String display, boolean mixed) {

    public static final String ALGORITHM = "results.mean@1.0.0";
    private static final MathContext EXACT = MathContext.DECIMAL128;

    public static Reportable numeric(List<ResultValue> replicates, @Nullable Integer decimals) {
        if (replicates.isEmpty()) {
            throw new IllegalArgumentException("no replicates");
        }
        List<BigDecimal> numbers = new ArrayList<>();
        for (ResultValue v : replicates) {
            BigDecimal n = v.number();
            if (v.qualifier() == null && n != null) {
                numbers.add(n);
            }
        }
        boolean qualified = numbers.size() < replicates.size();
        if (numbers.isEmpty()) {
            Set<String> shown = new LinkedHashSet<>();
            replicates.forEach(v -> shown.add(v.display()));
            ResultValue first = replicates.getFirst();
            return new Reportable(null, first.qualifier(), null, String.join(" / ", shown), shown.size() > 1);
        }
        BigDecimal sum = numbers.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal mean = sum.divide(BigDecimal.valueOf(numbers.size()), EXACT).stripTrailingZeros();
        return new Reportable(mean, null, null, format(mean, decimals), qualified);
    }

    public static Reportable text(List<ResultValue> replicates) {
        if (replicates.isEmpty()) {
            throw new IllegalArgumentException("no replicates");
        }
        Set<String> texts = new LinkedHashSet<>();
        replicates.forEach(v -> texts.add(v.display()));
        String joined = String.join(" / ", texts);
        return new Reportable(null, null, joined, joined, false);
    }

    /** USP rounding to {@code decimals} places, shown with exactly that many; unrounded when no decimals. */
    public static String format(BigDecimal value, @Nullable Integer decimals) {
        if (decimals == null) {
            return value.stripTrailingZeros().toPlainString();
        }
        BigDecimal rounded = value.setScale(decimals, RoundingMode.HALF_UP);
        String s = rounded.toPlainString();
        return rounded.signum() == 0 && s.startsWith("-") ? s.substring(1) : s;
    }
}
