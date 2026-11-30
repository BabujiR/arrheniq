package com.arrheniq.results;

import com.arrheniq.testsupport.Requirement;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * URS-RES-005, URS-OOT-001/002: OOS and alert against the rounded reportable value, replicate limits, qualified
 * results, and parity of the OOT check with eSTAR's out_of_trend.jrxml (BR-051).
 */
@Requirement({"URS-RES-005", "URS-OOT-001", "URS-OOT-002"})
class ResultFlagsTest {

    private static final ResultFlags.Limits ASSAY = limits("95", "105", "97", "103", "5", "5", null, null, 1);
    private static final ResultFlags.Limits IMPURITY = limits(null, "0.5", null, "0.4", null, "50", null, null, 2);

    private static ResultFlags.Limits limits(@Nullable String lower, @Nullable String upper,
                                             @Nullable String alertLower, @Nullable String alertUpper,
                                             @Nullable String varianceLower, @Nullable String varianceUpper,
                                             @Nullable String replicateLower, @Nullable String replicateUpper,
                                             @Nullable Integer decimals) {
        return new ResultFlags.Limits(bd(lower), bd(upper), bd(alertLower), bd(alertUpper), bd(varianceLower),
                bd(varianceUpper), bd(replicateLower), bd(replicateUpper), decimals);
    }

    private static @Nullable BigDecimal bd(@Nullable String s) {
        return s == null ? null : new BigDecimal(s);
    }

    private static ResultFlags.Flags flags(ResultFlags.Limits l, @Nullable String previous, String... replicates) {
        List<ResultValue> values = new ArrayList<>();
        for (String r : replicates) {
            values.add(ResultValue.numeric(r));
        }
        return ResultFlags.evaluate(l, Reportable.numeric(values, l.decimals()), values, bd(previous));
    }

    @Test
    void theRoundedValueIsComparedWithTheLimits() {
        assertFalse(flags(ASSAY, null, "98.7", "99.1").oos());
        assertFalse(flags(ASSAY, null, "105.04").oos(), "105.04 rounds to 105.0: conforms");
        ResultFlags.Flags high = flags(ASSAY, null, "105.04", "105.06");
        assertTrue(high.oos(), "105.05 rounds to 105.1");
        assertEquals("105.1 outside the specification 95–105", high.reason());
        assertTrue(flags(ASSAY, null, "94.94").oos());
        assertFalse(flags(ASSAY, null, "94.95").oos(), "94.95 rounds to 95.0");
    }

    @Test
    void alertsAreRaisedInsideTheSpecificationOnly() {
        ResultFlags.Flags alert = flags(ASSAY, null, "96.0");
        assertTrue(alert.alert());
        assertFalse(alert.oos());
        assertFalse(flags(ASSAY, null, "106").alert(), "OOS, not alert");
        assertFalse(flags(ASSAY, null, "103.04").alert());
    }

    @Test
    void replicatesOutsideTheReplicateLimitsMakeTheResultOos() {
        ResultFlags.Flags f = flags(limits("95", "105", null, null, null, null, "90", "110", 1), null,
                "89", "101", "99");
        assertTrue(f.oos(), "the mean 96.3 conforms, a replicate doesn't");
        assertEquals(List.of(true, false, false), f.replicateOos());
        assertEquals("1 replicate outside 90–110", f.reason());
        assertEquals(List.of(false), flags(ASSAY, null, "80").replicateOos(), "no replicate limits");
    }

    @Test
    void qualifiedResults() {
        assertFalse(flags(IMPURITY, null, "<LOQ").oos(), "below the LOQ conforms to an upper limit");
        assertFalse(flags(IMPURITY, null, "ND").alert());
        assertTrue(flags(IMPURITY, null, "<0.6").alert(), "<0.6 can't show conformance to 0.5");
        assertTrue(flags(IMPURITY, null, ">0.5").oos());
        assertTrue(flags(ASSAY, null, "<LOQ").oos(), "can't meet a lower limit");
        assertNull(flags(IMPURITY, "0.10", "<LOQ").changePct(), "no trend from a qualifier");
        assertEquals(ResultFlags.Flags.NONE, ResultFlags.evaluate(ASSAY, null, List.of(), null), "nothing entered");
    }

    @Test
    void ootIsTheChangeFromThePreviousTimePoint() {
        ResultFlags.Flags fell = flags(ASSAY, "100.0", "94.0");
        assertTrue(fell.oot() && fell.oos());
        assertEquals(new BigDecimal("6.00"), fell.changePct());
        String why = Objects.requireNonNull(fell.reason());
        assertTrue(why.contains("fell 6 % from 100.0"), why);
        assertFalse(flags(ASSAY, "100.0", "95.1").oot(), "4.9 %");
        assertTrue(flags(ASSAY, "100.0", "95.0").oot(), "exactly 5 %: legacy >=");
        ResultFlags.Flags rose = flags(IMPURITY, "0.20", "0.31");
        assertTrue(rose.oot());
        assertEquals(new BigDecimal("55.00"), rose.changePct());
        assertFalse(flags(IMPURITY, "0.31", "0.10").oot(), "no lower variance: falls aren't flagged");
        assertFalse(flags(ASSAY, "100.0", "100.0").oot());
        assertNull(flags(ASSAY, null, "94.0").changePct(), "the first time point has no trend");
    }

    /** eSTAR out_of_trend.jrxml without P_VARIANCE_PCT, transcribed (prev = 0 divides by the result). */
    private static boolean legacy(double result, double prev, @Nullable Double lower, @Nullable Double upper) {
        double delta = 100 * Math.abs((result - prev) / (prev == 0 ? result : prev));
        return (result > prev && upper != null && delta >= upper) || (result < prev && lower != null && delta >= lower);
    }

    @ParameterizedTest
    @CsvSource({
            "99.2, 96.6, 2, 2", "99.2, 97.3, 2, 2", "100.0, 102.0, 2, 2", "100.0, 101.9, 2, 2",
            "0.20, 0.31, 50, 50", "0.31, 0.20, 30, 50", "0, 0.05, 10, 10", "12.5, 12.5, 0, 0",
            "50.0, 45.0, 10, 20", "50.0, 55.0, 10, 20", "50.0, 60.0, 10, 20", "3.3, 2.2, 33.3, 50",
            "100.0, 104.996, 5, 5"
    })
    void ootMatchesEstar(String previous, String result, String lower, String upper) {
        ResultFlags.Limits l = limits(null, null, null, null, lower, upper, null, null, null);
        boolean expected = legacy(Double.parseDouble(result), Double.parseDouble(previous),
                Double.parseDouble(lower), Double.parseDouble(upper));
        assertEquals(expected, flags(l, previous, result).oot(), previous + " → " + result);
    }
}
