package com.arrheniq.scheduling.labels;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * URS-LBL-002: the label barcodes. Expected values come from independent encoders: the Code 128 modules from
 * ReportLab's Code128, the Data Matrix symbols from ReportLab's ECC 200 placement and Reed-Solomon code with
 * ASCII encodation (and the ISO 16022 fixed corner for 12×12, which ReportLab's 44×44-only code doesn't need).
 */
@Requirement("URS-LBL-002")
class BarcodeTest {

    private static String modules(boolean[] bars) {
        StringBuilder b = new StringBuilder();
        for (boolean bar : bars) {
            b.append(bar ? '1' : '0');
        }
        return b.toString();
    }

    private static String rows(boolean[][] m) {
        StringBuilder b = new StringBuilder();
        for (boolean[] row : m) {
            b.append(modules(row)).append('/');
        }
        return b.toString();
    }

    @Test
    void code128UsesSetCForTheStudyIdAndMatchesAReferenceEncoder() {
        assertEquals("1101001110011100100110110110011001100110110010111101110100110111001001110110011001011100100100"
                + "011001100011101011", modules(Code128.encode("260001-03")));
        assertEquals(List.of(105, 26, 0, 1, 100, 13, 16, 19, 4, 106), Code128.symbols("260001-03"));
    }

    @Test
    void code128SwitchesSetsForDigitRunsAndChecksItsInput() {
        assertEquals(List.of(104, 33, 99, 12, 34, 56, 100, 34, 80, 106), Code128.symbols("A123456B"));
        assertEquals(List.of(104, 88, 89, 106), Code128.symbols("x"));
        assertThrows(IllegalArgumentException.class, () -> Code128.encode(""));
        assertThrows(IllegalArgumentException.class, () -> Code128.encode("é"));
    }

    @Test
    void dataMatrixPicksTheSmallestSymbolAndMatchesAReferenceEncoder() {
        assertEquals("101010101010/110011101101/100010110010/101000000101/110010110010/100000000001/111100011110/"
                + "110110110111/110110111100/110000101101/100000000010/111111111111/",
                rows(DataMatrix.encode("260001-03")));
        assertEquals("101010101010101010/101011101001100001/100010110110110010/101011000100101011/"
                + "100010010010101010/111101000100010001/100010010010110100/100101010110001011/"
                + "101011001000011000/100100101110101011/110111110001110010/111000010001011011/"
                + "100000001010111010/111001110111111001/110101111011011000/101010100100100101/"
                + "110010000110011000/111111111111111111/", rows(DataMatrix.encode("PAR-500 P-2611 3M")));
    }

    @Test
    void dataMatrixAsciiEncodationPacksDigitPairs() {
        assertEquals(List.of(156, 130, 131, 46, 133), DataMatrix.asciiCodewords("260001-03"));
        assertEquals(26, DataMatrix.encode("ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijkl").length);
        assertThrows(IllegalArgumentException.class, () -> DataMatrix.encode("x".repeat(60)));
    }
}
