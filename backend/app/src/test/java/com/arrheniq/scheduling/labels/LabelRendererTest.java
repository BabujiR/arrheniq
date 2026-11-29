package com.arrheniq.scheduling.labels;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** URS-LBL-002/003: labels as PDF (label pages or a Letter sheet) and ZPL, the same bytes every time. */
@Requirement({"URS-LBL-002", "URS-LBL-003"})
class LabelRendererTest {

    private static List<LabelRenderer.Label> labels(int n) {
        List<LabelRenderer.Label> out = new ArrayList<>();
        for (int i = 1; i <= n; i++) {
            out.add(new LabelRenderer.Label("260001-03", "260001", "PAR-500", "Paracetamol 500 mg (tablets)", "P-2611",
                    "25 °C ± 2 °C / 60 % RH", "CH-01", "3M", "Mon 30 Nov 2026", "Blister", "SPEC-PAR-500 v1",
                    i + "/" + n));
        }
        return out;
    }

    private static String latin1(byte[] b) {
        return new String(b, StandardCharsets.ISO_8859_1);
    }

    @Test
    void aPdfHasOnePagePerLabelAValidCrossReferenceAndNoDate() {
        byte[] pdf = LabelRenderer.render(LabelRenderer.Template.STD_2D, LabelRenderer.Format.PDF_LABELS, labels(3), "t");
        String s = latin1(pdf);
        assertTrue(s.startsWith("%PDF-1.4") && s.endsWith("%%EOF\n"));
        assertTrue(s.contains("/Count 3") && s.contains("/MediaBox [0 0 144 72]") && !s.contains("CreationDate"), s);
        // every xref offset points at "n 0 obj"
        Matcher xref = Pattern.compile("(\\d{10}) 00000 n").matcher(s);
        int object = 1;
        while (xref.find()) {
            int offset = Integer.parseInt(xref.group(1));
            assertTrue(s.startsWith(object + " 0 obj", offset), "object " + object);
            object++;
        }
        assertEquals(5 + 2 * 3 + 1, object);
        // WinAnsi text: the parentheses are escaped, ° and ± are octal codes
        assertTrue(s.contains("Paracetamol 500 mg \\(") && s.contains("25 \\260C \\261 2"), s);
        assertArrayEquals(pdf, LabelRenderer.render(LabelRenderer.Template.STD_2D, LabelRenderer.Format.PDF_LABELS,
                labels(3), "t"), "deterministic");
    }

    @Test
    void aSheetHoldsThirtySmallOrSixLargeLabelsPerPage() {
        assertTrue(latin1(LabelRenderer.render(LabelRenderer.Template.STD_1D, LabelRenderer.Format.PDF_SHEET,
                labels(31), "t")).contains("/Count 2 "));
        assertTrue(latin1(LabelRenderer.render(LabelRenderer.Template.LARGE_2D, LabelRenderer.Format.PDF_SHEET,
                labels(6), "t")).contains("/Count 1 "));
    }

    @Test
    void zplCarriesTheBarcodeForThePrinterToDraw() {
        String zpl = new String(LabelRenderer.render(LabelRenderer.Template.STD_2D, LabelRenderer.Format.ZPL, labels(2),
                "t"), StandardCharsets.UTF_8);
        assertEquals(2, zpl.split("\\^XA", -1).length - 1);
        assertTrue(zpl.contains("^BXN,5,200^FD260001-03^FS") && zpl.contains("^PW406^LL203")
                && zpl.contains("^FD25 °C ± 2 °C / 60 % RH^FS"), zpl);
        String oneD = new String(LabelRenderer.render(LabelRenderer.Template.STD_1D, LabelRenderer.Format.ZPL, labels(1),
                "t"), StandardCharsets.UTF_8);
        assertTrue(oneD.contains("^BCN,70,N,N,N^FD260001-03^FS"), oneD);
    }
}
