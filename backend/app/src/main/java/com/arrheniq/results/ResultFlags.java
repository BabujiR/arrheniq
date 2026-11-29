package com.arrheniq.results;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.MathContext;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * OOS, alert and OOT flags of one result (URS-RES-005, URS-OOT-001/002). Pure.
 *
 * <p><b>OOS / alert</b> (eSTAR BR-047, BR-050): the reportable value <em>as rounded</em> to the specification's
 * decimals (USP &lt;General Notices 7.20&gt;: the rounded value is compared with the limit) outside
 * [lower, upper] is OOS; otherwise outside [alert lower, alert upper] is an alert. Either limit may be missing.
 * Qualified results: "below" ({@code <LOQ}, {@code <LOD}, {@code ND}, {@code <x}) can't meet a lower limit, so they
 * are OOS when there is one; {@code <x} with x above the upper limit can't show conformance, so it's an alert;
 * {@code >x} is OOS when x reaches the upper limit. Replicates are checked too where the specification has
 * replicate limits ({@code replicate_rule} {"lower", "upper"}); any replicate outside makes the result OOS
 * (eSTAR checked only the mean, BR-050 improved). Text tests aren't evaluated automatically.
 *
 * <p><b>OOT</b> (BR-051, legacy-compatible method {@value #OOT_METHOD}): the change from the previous time point's
 * result of the same test, Δ% = 100 · |result − previous| / (previous ≠ 0 ? previous : result); OOT when the
 * value rose by at least the upper variance % or fell by at least the lower variance %.
 */
public final class ResultFlags {

    public static final String OOT_METHOD = "results.oot-change@1.0.0";
    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);

    /** The specification of a test as the flags need it. */
    public record Limits(@Nullable BigDecimal lower, @Nullable BigDecimal upper, @Nullable BigDecimal alertLower,
                         @Nullable BigDecimal alertUpper, @Nullable BigDecimal varianceLowerPct,
                         @Nullable BigDecimal varianceUpperPct, @Nullable BigDecimal replicateLower,
                         @Nullable BigDecimal replicateUpper, @Nullable Integer decimals) { }

    /**
     * The flags. {@code replicateOos}: per replicate (in the order given), true when outside the replicate limits.
     * {@code changePct}: the OOT change, rounded to 2 decimals for display (the check uses the exact change), when
     * there was a previous value.
     */
    public record Flags(boolean oos, boolean alert, boolean oot, @Nullable String reason,
                        @Nullable BigDecimal previous, @Nullable BigDecimal changePct, List<Boolean> replicateOos) {

        public static final Flags NONE = new Flags(false, false, false, null, null, null, List.of());
    }

    private ResultFlags() {
    }

    /**
     * @param reportable the reportable result (null: nothing entered yet)
     * @param replicates the replicates in order
     * @param previous   the previous time point's rounded numeric result of this test, if any
     */
    public static Flags evaluate(Limits limits, @Nullable Reportable reportable, List<ResultValue> replicates,
                                 @Nullable BigDecimal previous) {
        if (reportable == null || reportable.text() != null) {
            return Flags.NONE;
        }
        List<String> reasons = new ArrayList<>();
        boolean oos = false;
        boolean alert = false;

        List<Boolean> replicateOos = new ArrayList<>();
        for (ResultValue v : replicates) {
            BigDecimal n = v.number();
            boolean out = v.isNumber() && n != null && outside(n, limits.replicateLower(), limits.replicateUpper());
            replicateOos.add(out);
            if (out) {
                oos = true;
            }
        }
        long outCount = replicateOos.stream().filter(b -> b).count();
        if (outCount > 0) {
            reasons.add(outCount + (outCount == 1 ? " replicate" : " replicates") + " outside "
                    + range(limits.replicateLower(), limits.replicateUpper()));
        }

        BigDecimal value = rounded(reportable, limits.decimals());
        String qualifier = reportable.qualifier();
        if (value != null) {
            if (outside(value, limits.lower(), limits.upper())) {
                oos = true;
                reasons.add(value.toPlainString() + " outside the specification " + range(limits.lower(),
                        limits.upper()));
            } else if (outside(value, limits.alertLower(), limits.alertUpper())) {
                alert = true;
                reasons.add(value.toPlainString() + " outside the alert limits " + range(limits.alertLower(),
                        limits.alertUpper()));
            }
        } else if (qualifier != null) {
            BigDecimal bound = qualifierBound(replicates);
            switch (qualifier) {
                case "LT", "LOQ", "LOD", "ND" -> {
                    if (limits.lower() != null) {
                        oos = true;
                        reasons.add(reportable.display() + " can't meet the lower limit " + limits.lower());
                    } else if (bound != null && limits.upper() != null && bound.compareTo(limits.upper()) > 0) {
                        alert = true;
                        reasons.add(reportable.display() + " doesn't show conformance to the upper limit "
                                + limits.upper());
                    }
                }
                case "GT" -> {
                    if (bound != null && limits.upper() != null && bound.compareTo(limits.upper()) >= 0) {
                        oos = true;
                        reasons.add(reportable.display() + " is above the upper limit " + limits.upper());
                    }
                }
                default -> {
                    // NT, NA: nothing to evaluate
                }
            }
        }

        boolean oot = false;
        BigDecimal change = null;
        if (value != null && previous != null) {
            BigDecimal base = previous.signum() != 0 ? previous : value;
            if (base.signum() != 0) {
                BigDecimal exact = value.subtract(previous).divide(base, MathContext.DECIMAL64).abs()
                        .multiply(HUNDRED);
                change = exact.setScale(2, RoundingMode.HALF_UP);
                int direction = value.compareTo(previous);
                BigDecimal limit = direction > 0 ? limits.varianceUpperPct()
                        : direction < 0 ? limits.varianceLowerPct() : null;
                if (limit != null && exact.compareTo(limit) >= 0) {
                    oot = true;
                    reasons.add((direction > 0 ? "rose " : "fell ") + change.stripTrailingZeros().toPlainString()
                            + " % from " + previous.toPlainString() + " at the previous time point (limit "
                            + limit.stripTrailingZeros().toPlainString() + " %)");
                }
            }
        }
        return new Flags(oos, alert, oot, reasons.isEmpty() ? null : String.join("; ", reasons), previous, change,
                replicateOos);
    }

    /** The value compared with the limits: rounded to the specification's decimals; null for qualifiers. */
    public static @Nullable BigDecimal rounded(Reportable reportable, @Nullable Integer decimals) {
        BigDecimal n = reportable.numeric();
        if (n == null) {
            return null;
        }
        return decimals == null ? n : n.setScale(decimals, RoundingMode.HALF_UP);
    }

    private static @Nullable BigDecimal qualifierBound(List<ResultValue> replicates) {
        BigDecimal max = null;
        for (ResultValue v : replicates) {
            BigDecimal n = v.number();
            if (v.qualifier() != null && n != null && (max == null || n.compareTo(max) > 0)) {
                max = n;
            }
        }
        return max;
    }

    private static boolean outside(BigDecimal v, @Nullable BigDecimal lower, @Nullable BigDecimal upper) {
        return (lower != null && v.compareTo(lower) < 0) || (upper != null && v.compareTo(upper) > 0);
    }

    private static String range(@Nullable BigDecimal lower, @Nullable BigDecimal upper) {
        if (lower != null && upper != null) {
            return lower.toPlainString() + "–" + upper.toPlainString();
        }
        return lower != null ? "≥ " + lower.toPlainString() : "≤ " + (upper == null ? "" : upper.toPlainString());
    }
}
