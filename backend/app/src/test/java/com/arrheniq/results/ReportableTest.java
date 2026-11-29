package com.arrheniq.results;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * URS-RES-002/003/004: replicate parsing and the reportable value, and parity with eSTAR's average (BR-040):
 * eSTAR averaged in binary floating point and rounded with Flex "NEAREST" (Math.round(x · 10^p) / 10^p). ArrheniQ
 * gives the same display except where floating point lands just below a half (documented correction).
 */
@Requirement({"URS-RES-002", "URS-RES-003", "URS-RES-004"})
class ReportableTest {

    private static List<ResultValue> values(String... inputs) {
        List<ResultValue> out = new ArrayList<>();
        for (String s : inputs) {
            out.add(ResultValue.numeric(s));
        }
        return out;
    }

    /** eSTAR's NewStudyTestResultVO.getAverage, transcribed (non-numbers silently skipped). */
    private static String estar(int precision, List<String> replicates) {
        double total = 0;
        int n = 0;
        for (String r : replicates) {
            try {
                total += Double.parseDouble(r);
                n++;
            } catch (NumberFormatException e) {
                // skipped, as in eSTAR
            }
        }
        double pow = Math.pow(10, precision);
        return String.format(Locale.ROOT, "%." + precision + "f", Math.round(total / n * pow) / pow);
    }

    @ParameterizedTest(name = "{0} decimals: {1}")
    @CsvSource(delimiter = ';', value = {
        "2;98.7 99.1 98.9;98.90",
        "1;99.25 99.35;99.3",
        "0;79.5;80",
        "2;0.057;0.06",
        "3;0.0125 0.0135;0.013",
        "1;100.05;100.1",
        "2;2.675;2.68",
        "1;97.0 <LOQ 98.0;97.5",
        "2;4.35 4.45;4.40",
        "1;0.15;0.2",
        "2;10.125 10.135;10.13",
    })
    void sameAsEstar(int decimals, String replicates, String expected) {
        List<String> inputs = Arrays.asList(replicates.split(" "));
        assertEquals(expected, Reportable.numeric(values(inputs.toArray(String[]::new)), decimals).display());
        assertEquals(expected, estar(decimals, inputs), "eSTAR");
    }

    @ParameterizedTest(name = "{1} to {0} decimals: eSTAR {3}, ArrheniQ {2}")
    @CsvSource(delimiter = ';', value = {
        "2;1.005;1.01;1.00",
        "2;1.015;1.02;1.01",
    })
    void correctedWhereFloatingPointRoundedAHalfDown(int decimals, String value, String arrheniq, String estar) {
        assertEquals(arrheniq, Reportable.numeric(values(value), decimals).display());
        assertEquals(estar, estar(decimals, List.of(value)), "eSTAR's binary rounding");
    }

    @Test
    void theUnroundedMeanIsKeptAndNegativeValuesWork() {
        Reportable r = Reportable.numeric(values("98.7", "99.1", "98.95"), 1);
        assertEquals(new BigDecimal("98.91666666666666666666666666666667"), r.numeric());
        assertEquals("98.9", r.display());
        assertEquals("-1.3", Reportable.numeric(values("-1.25", "-1.25"), 1).display(), "half away from zero");
        assertEquals("98.916", Reportable.numeric(values("98.916"), null).display(), "no decimals: unrounded");
    }

    @Test
    void qualifiedReplicatesAreExcludedAndFlagged() {
        Reportable mixed = Reportable.numeric(values("97.0", "<LOQ", "98.0"), 1);
        assertEquals("97.5", mixed.display());
        assertTrue(mixed.mixed());
        Reportable all = Reportable.numeric(values("<LOQ", "LOQ"), 2);
        assertNull(all.numeric());
        assertEquals("LOQ", all.qualifier());
        assertEquals("<LOQ", all.display());
        assertFalse(all.mixed());
        assertEquals("<0.05 / ND", Reportable.numeric(values("<0.05", "ND"), 2).display());
    }

    @Test
    void inputsAreParsedOrRefused() {
        assertEquals("LT", ResultValue.numeric("< 0.05").qualifier());
        assertEquals(new BigDecimal("0.05"), ResultValue.numeric("<0.05").number());
        assertEquals("ND", ResultValue.numeric("nd").qualifier());
        assertEquals(new BigDecimal("-0.5"), ResultValue.numeric("-.5").number());
        assertThrows(IllegalArgumentException.class, () -> ResultValue.numeric("12,5"));
        assertThrows(IllegalArgumentException.class, () -> ResultValue.numeric("abc"));
        assertEquals("Conforms / White", Reportable.text(List.of(ResultValue.text("Conforms"),
                ResultValue.text("White"))).display());
    }
}
