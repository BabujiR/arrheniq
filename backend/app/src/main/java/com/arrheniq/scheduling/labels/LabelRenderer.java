package com.arrheniq.scheduling.labels;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;

/**
 * Renders sample labels from the three fixed templates (URS-LBL-002/003; designer in release 1.1) as PDF (one label
 * per page at label size, or a Letter sheet for office printers) or as ZPL for Zebra printers (203 dpi). Every
 * label carries the time point's barcode ({@code <study ID>-<time point number>}), which the pull scan checks.
 * Pure: the same labels always give the same bytes.
 */
public final class LabelRenderer {

    /** The fixed templates (codes as provisioned in V11). Sizes in points. */
    public enum Template {
        /** 2" × 1": Data Matrix left, text right. */
        STD_2D(144, 72, Symbology.DATAMATRIX),
        /** 2.5" × 1": text above, Code 128 below. */
        STD_1D(180, 72, Symbology.CODE128),
        /** 4" × 3" for trays and boxes: all fields and a large Data Matrix. */
        LARGE_2D(288, 216, Symbology.DATAMATRIX);

        final double width;
        final double height;
        final Symbology symbology;

        Template(double width, double height, Symbology symbology) {
            this.width = width;
            this.height = height;
            this.symbology = symbology;
        }

        public static Template of(String code) {
            return valueOf(code.toUpperCase(Locale.ROOT));
        }
    }

    enum Symbology { DATAMATRIX, CODE128 }

    /** Output formats. */
    public enum Format {
        /** PDF, one label per page at label size (label printers). */
        PDF_LABELS("application/pdf", "pdf"),
        /** PDF on Letter sheets: 3 × 10 small labels or 2 × 3 large ones (office printers). */
        PDF_SHEET("application/pdf", "pdf"),
        /** ZPL II for Zebra label printers, 203 dpi. */
        ZPL("application/vnd.zebra-zpl", "zpl");

        public final String contentType;
        public final String extension;

        Format(String contentType, String extension) {
            this.contentType = contentType;
            this.extension = extension;
        }
    }

    /** What one label shows. {@code copy} is "1/3" etc. */
    public record Label(String barcode, String studyCode, String productCode, String productName, String lotNumber,
                        String condition, String location, String timepoint, String pullDate, String fill,
                        String specification, String copy) { }

    private static final double SHEET_W = 612;
    private static final double SHEET_H = 792;

    private LabelRenderer() {
    }

    public static byte[] render(Template template, Format format, List<Label> labels, String title) {
        if (labels.isEmpty()) {
            throw new IllegalArgumentException("no labels");
        }
        return switch (format) {
            case PDF_LABELS -> {
                PdfDocument pdf = new PdfDocument(title);
                for (Label l : labels) {
                    draw(pdf.page(template.width, template.height), template, l, 0, 0);
                }
                yield pdf.toBytes();
            }
            case PDF_SHEET -> sheet(template, labels, title);
            case ZPL -> zpl(template, labels).getBytes(StandardCharsets.UTF_8);
        };
    }

    // ------------------------------------------------------------------ PDF

    private static byte[] sheet(Template t, List<Label> labels, String title) {
        boolean large = t == Template.LARGE_2D;
        int cols = large ? 2 : 3;
        int rows = large ? 3 : 10;
        double cellW = large ? 288 : 189;       // Avery 5164-like 4" × 3⅓", Avery 5160-like 2⅝" × 1"
        double cellH = large ? 240 : 72;
        double gapX = large ? 12 : 9;
        double left = (SHEET_W - cols * cellW - (cols - 1) * gapX) / 2;
        double top = 36;
        PdfDocument pdf = new PdfDocument(title);
        PdfDocument.Page page = pdf.page(SHEET_W, SHEET_H);
        for (int i = 0; i < labels.size(); i++) {
            int slot = i % (cols * rows);
            if (slot == 0 && i > 0) {
                page = pdf.page(SHEET_W, SHEET_H);
            }
            int r = slot / cols;
            int c = slot % cols;
            double x = left + c * (cellW + gapX) + (cellW - t.width) / 2;
            double y = SHEET_H - top - (r + 1) * cellH + (cellH - t.height) / 2;
            draw(page, t, labels.get(i), x, y);
        }
        return pdf.toBytes();
    }

    private static void draw(PdfDocument.Page p, Template t, Label l, double x, double y) {
        switch (t) {
            case STD_2D -> {
                double side = 52;
                dataMatrix(p, l.barcode(), x + 8, y + (t.height - side) / 2, side);
                double tx = x + 66;
                double w = t.width - 70;
                p.fitText(tx, y + 58, 8, true, l.studyCode() + " · " + l.timepoint(), w);
                p.fitText(tx, y + 48, 6, false, l.productName(), w);
                p.fitText(tx, y + 39, 6, false, "Lot " + l.lotNumber(), w);
                p.fitText(tx, y + 30, 6, false, l.condition(), w);
                p.fitText(tx, y + 21, 6, false, "Pull " + l.pullDate(), w);
                p.fitText(tx, y + 12, 5.5, false, l.barcode() + "   " + l.copy(), w);
            }
            case STD_1D -> {
                double w = t.width - 12;
                p.fitText(x + 6, y + 61, 8, true, l.studyCode() + " · " + l.timepoint() + " · Lot "
                        + l.lotNumber(), w);
                p.fitText(x + 6, y + 52, 6, false, l.productName(), w);
                p.fitText(x + 6, y + 44, 6, false, l.condition() + " · pull " + l.pullDate(), w);
                code128(p, l.barcode(), x + 6, y + 12, w, 26);
                p.fitText(x + 6, y + 4, 5.5, false, l.barcode() + "   " + l.copy(), w);
            }
            case LARGE_2D -> {
                double w = t.width - 24;
                p.fitText(x + 12, y + 190, 14, true, l.studyCode() + " · " + l.timepoint(), w);
                p.fitText(x + 12, y + 174, 9, true, l.productCode() + " · " + l.productName(), w);
                double tw = w - 100;
                p.fitText(x + 12, y + 156, 9, false, "Lot " + l.lotNumber(), tw);
                p.fitText(x + 12, y + 142, 9, false, l.condition(), tw);
                p.fitText(x + 12, y + 128, 9, false, "Location " + l.location(), tw);
                p.fitText(x + 12, y + 114, 9, false, "Pull date " + l.pullDate(), tw);
                p.fitText(x + 12, y + 100, 9, false, "Container " + l.fill(), tw);
                p.fitText(x + 12, y + 86, 9, false, "Specification " + l.specification(), tw);
                dataMatrix(p, l.barcode(), x + t.width - 102, y + 70, 90);
                p.fitText(x + 12, y + 14, 8, false, l.barcode() + "   " + l.copy(), w);
            }
        }
    }

    /** A Data Matrix with a one-module quiet zone inside {@code side} points. */
    private static void dataMatrix(PdfDocument.Page p, String data, double x, double y, double side) {
        boolean[][] m = DataMatrix.encode(data);
        int n = m.length;
        double module = side / (n + 2);
        for (int r = 0; r < n; r++) {
            for (int c = 0; c < n; c++) {
                if (m[r][c]) {
                    p.rect(x + (c + 1) * module, y + side - (r + 2) * module, module, module);
                }
            }
        }
    }

    /** Code 128 bars filling {@code width} (quiet zones of 10 modules included). */
    private static void code128(PdfDocument.Page p, String data, double x, double y, double width, double height) {
        boolean[] bars = Code128.encode(data);
        double module = width / (bars.length + 20);
        int i = 0;
        while (i < bars.length) {
            if (!bars[i]) {
                i++;
                continue;
            }
            int start = i;
            while (i < bars.length && bars[i]) {
                i++;
            }
            p.rect(x + (10 + start) * module, y, (i - start) * module, height);
        }
    }

    // ------------------------------------------------------------------ ZPL (203 dpi)

    private static String zpl(Template t, List<Label> labels) {
        StringBuilder z = new StringBuilder();
        int w = dots(t.width);
        int h = dots(t.height);
        for (Label l : labels) {
            z.append("^XA^CI28^PW").append(w).append("^LL").append(h).append('\n');
            switch (t) {
                case STD_2D -> {
                    z.append("^FO20,30^BXN,5,200^FD").append(field(l.barcode())).append("^FS\n");
                    text(z, 180, 18, 24, true, l.studyCode() + " · " + l.timepoint());
                    text(z, 180, 50, 18, false, l.productName());
                    text(z, 180, 74, 18, false, "Lot " + l.lotNumber());
                    text(z, 180, 98, 18, false, l.condition());
                    text(z, 180, 122, 18, false, "Pull " + l.pullDate());
                    text(z, 180, 150, 16, false, l.barcode() + "   " + l.copy());
                }
                case STD_1D -> {
                    text(z, 16, 12, 24, true, l.studyCode() + " · " + l.timepoint() + " · Lot " + l.lotNumber());
                    text(z, 16, 42, 18, false, l.productName());
                    text(z, 16, 64, 18, false, l.condition() + " · pull " + l.pullDate());
                    z.append("^FO16,92^BY2^BCN,70,N,N,N^FD").append(field(l.barcode())).append("^FS\n");
                    text(z, 16, 170, 16, false, l.barcode() + "   " + l.copy());
                }
                case LARGE_2D -> {
                    text(z, 30, 24, 40, true, l.studyCode() + " · " + l.timepoint());
                    text(z, 30, 72, 26, true, l.productCode() + " · " + l.productName());
                    int line = 112;
                    for (String s : List.of("Lot " + l.lotNumber(), l.condition(), "Location " + l.location(),
                            "Pull date " + l.pullDate(), "Container " + l.fill(), "Specification " + l.specification())) {
                        text(z, 30, line, 24, false, s);
                        line += 34;
                    }
                    z.append("^FO560,120^BXN,10,200^FD").append(field(l.barcode())).append("^FS\n");
                    text(z, 30, 560, 22, false, l.barcode() + "   " + l.copy());
                }
            }
            z.append("^PQ1^XZ\n");
        }
        return z.toString();
    }

    private static void text(StringBuilder z, int x, int y, int height, boolean bold, String s) {
        z.append("^FO").append(x).append(',').append(y).append("^A0N,").append(height).append(',')
                .append(bold ? height : height * 9 / 10).append("^FD").append(field(s)).append("^FS\n");
    }

    /** ZPL field data: ^ and ~ are commands, so they are replaced. */
    private static String field(String s) {
        return s.replace('^', ' ').replace('~', '-');
    }

    private static int dots(double points) {
        return (int) Math.round(points * 203 / 72);
    }
}
