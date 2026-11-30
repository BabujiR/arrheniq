package com.arrheniq.scheduling.labels;

import java.io.ByteArrayOutputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * A small PDF 1.4 writer for labels: pages of any size, filled rectangles (barcode bars and modules) and text in
 * the standard Helvetica fonts (WinAnsi, so °, ±, µ print). No embedded fonts, no images and no dates, so the same
 * labels always give the same bytes; the print log keeps their SHA-256 (URS-LBL-002). Units are PDF points
 * (1/72 inch), origin bottom left.
 */
public final class PdfDocument {

    private static final Charset WIN_ANSI = Charset.forName("windows-1252");
    /** Glyph widths (1/1000 em) of Helvetica and Helvetica-Bold, WinAnsi code points 0..255. */
    private static final int[] HELVETICA = {
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        278, 278, 355, 556, 556, 889, 667, 191, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 278, 278, 584, 584, 584, 556,
        1015, 667, 667, 722, 722, 667, 611, 778, 722, 278, 500, 667, 556, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 278, 278, 278, 469, 556,
        333, 556, 556, 500, 556, 556, 278, 556, 556, 222, 222, 500, 222, 833, 556, 556,
        556, 556, 333, 500, 278, 556, 500, 722, 500, 500, 500, 334, 260, 334, 584, 350,
        556, 350, 222, 556, 333, 1000, 556, 556, 333, 1000, 667, 333, 1000, 350, 611, 350,
        350, 222, 222, 333, 333, 350, 556, 1000, 333, 1000, 500, 333, 944, 350, 500, 667,
        278, 333, 556, 556, 556, 556, 260, 556, 333, 737, 370, 556, 584, 333, 737, 333,
        400, 584, 333, 333, 333, 556, 537, 278, 333, 333, 365, 556, 834, 834, 834, 611,
        667, 667, 667, 667, 667, 667, 1000, 722, 667, 667, 667, 667, 278, 278, 278, 278,
        722, 722, 778, 778, 778, 778, 778, 584, 778, 722, 722, 722, 722, 667, 667, 611,
        556, 556, 556, 556, 556, 556, 889, 500, 556, 556, 556, 556, 278, 278, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 584, 611, 556, 556, 556, 556, 500, 556, 500
    };
    private static final int[] HELVETICA_BOLD = {
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
        278, 333, 474, 556, 556, 889, 722, 238, 333, 333, 389, 584, 278, 333, 278, 278,
        556, 556, 556, 556, 556, 556, 556, 556, 556, 556, 333, 333, 584, 584, 584, 611,
        975, 722, 722, 722, 722, 667, 611, 778, 722, 278, 556, 722, 611, 833, 722, 778,
        667, 778, 722, 667, 611, 722, 667, 944, 667, 667, 611, 333, 278, 333, 584, 556,
        333, 556, 611, 556, 611, 556, 333, 611, 611, 278, 278, 556, 278, 889, 611, 611,
        611, 611, 389, 556, 333, 611, 556, 778, 556, 556, 500, 389, 280, 389, 584, 350,
        556, 350, 278, 556, 500, 1000, 556, 556, 333, 1000, 667, 333, 1000, 350, 611, 350,
        350, 278, 278, 500, 500, 350, 556, 1000, 333, 1000, 556, 333, 944, 350, 500, 667,
        278, 333, 556, 556, 556, 556, 280, 556, 333, 737, 370, 556, 584, 333, 737, 333,
        400, 584, 333, 333, 333, 611, 556, 278, 333, 333, 365, 556, 834, 834, 834, 611,
        722, 722, 722, 722, 722, 722, 1000, 722, 667, 667, 667, 667, 278, 278, 278, 278,
        722, 722, 778, 778, 778, 778, 778, 584, 778, 722, 722, 722, 722, 667, 667, 611,
        556, 556, 556, 556, 556, 556, 889, 556, 556, 556, 556, 556, 278, 278, 278, 278,
        611, 611, 611, 611, 611, 611, 611, 584, 611, 611, 611, 611, 611, 556, 611, 556
    };

    /** One page; draw on it, then add more pages to the document. */
    public static final class Page {
        private final double width;
        private final double height;
        private final StringBuilder content = new StringBuilder();

        private Page(double width, double height) {
            this.width = width;
            this.height = height;
        }

        /** A filled black rectangle. */
        public Page rect(double x, double y, double w, double h) {
            content.append(num(x)).append(' ').append(num(y)).append(' ').append(num(w)).append(' ').append(num(h))
                    .append(" re f\n");
            return this;
        }

        /** Text with its baseline at (x, y). */
        public Page text(double x, double y, double size, boolean bold, String text) {
            content.append("BT /").append(bold ? "F2" : "F1").append(' ').append(num(size)).append(" Tf ")
                    .append(num(x)).append(' ').append(num(y)).append(" Td (").append(escape(text)).append(") Tj ET\n");
            return this;
        }

        /** Text cut with an ellipsis to fit {@code maxWidth}. */
        public Page fitText(double x, double y, double size, boolean bold, String text, double maxWidth) {
            return text(x, y, size, bold, fit(text, size, bold, maxWidth));
        }
    }

    private final String title;
    private final List<Page> pages = new ArrayList<>();

    public PdfDocument(String title) {
        this.title = title;
    }

    public Page page(double width, double height) {
        Page p = new Page(width, height);
        pages.add(p);
        return p;
    }

    public int pageCount() {
        return pages.size();
    }

    /** Width of the text in points. */
    public static double width(String text, double size, boolean bold) {
        int[] widths = bold ? HELVETICA_BOLD : HELVETICA;
        double total = 0;
        for (byte b : printable(text).getBytes(WIN_ANSI)) {
            total += widths[b & 0xFF];
        }
        return total * size / 1000;
    }

    /** The text, shortened with "…" if needed, so it is at most {@code maxWidth} points wide. */
    public static String fit(String text, double size, boolean bold, double maxWidth) {
        String t = printable(text);
        if (width(t, size, bold) <= maxWidth) {
            return t;
        }
        while (!t.isEmpty() && width(t + "…", size, bold) > maxWidth) {
            t = t.substring(0, t.length() - 1);
        }
        return t.stripTrailing() + "…";
    }

    public byte[] toBytes() {
        if (pages.isEmpty()) {
            throw new IllegalStateException("a PDF needs at least one page");
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();
        write(out, "%PDF-1.4\n%âãÏÓ\n");
        int pageCount = pages.size();
        int firstPage = 6;                            // 1 catalog, 2 pages, 3+4 fonts, 5 info
        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < pageCount; i++) {
            kids.append(firstPage + 2 * i).append(" 0 R ");
        }
        object(out, offsets, "<< /Type /Catalog /Pages 2 0 R >>");
        object(out, offsets, "<< /Type /Pages /Kids [" + kids.toString().trim() + "] /Count " + pageCount + " >>");
        object(out, offsets, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>");
        object(out, offsets, "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica-Bold /Encoding /WinAnsiEncoding >>");
        object(out, offsets, "<< /Producer (ArrheniQ) /Title (" + escape(title) + ") >>");
        for (int i = 0; i < pageCount; i++) {
            Page p = pages.get(i);
            object(out, offsets, "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 " + num(p.width) + " " + num(p.height)
                    + "] /Resources << /Font << /F1 3 0 R /F2 4 0 R >> >> /Contents " + (firstPage + 2 * i + 1)
                    + " 0 R >>");
            byte[] stream = p.content.toString().getBytes(WIN_ANSI);
            offsets.add(out.size());
            write(out, (offsets.size()) + " 0 obj\n<< /Length " + stream.length + " >>\nstream\n");
            out.writeBytes(stream);
            write(out, "\nendstream\nendobj\n");
        }
        int xref = out.size();
        StringBuilder x = new StringBuilder();
        x.append("xref\n0 ").append(offsets.size() + 1).append("\n0000000000 65535 f \n");
        for (int offset : offsets) {
            x.append(String.format(Locale.ROOT, "%010d 00000 n \n", offset));
        }
        x.append("trailer\n<< /Size ").append(offsets.size() + 1).append(" /Root 1 0 R /Info 5 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        write(out, x.toString());
        return out.toByteArray();
    }

    private static void object(ByteArrayOutputStream out, List<Integer> offsets, String body) {
        offsets.add(out.size());
        write(out, offsets.size() + " 0 obj\n" + body + "\nendobj\n");
    }

    private static void write(ByteArrayOutputStream out, String s) {
        out.writeBytes(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    /** Characters WinAnsi can't show become '?'; control characters become spaces. */
    private static String printable(String text) {
        StringBuilder b = new StringBuilder(text.length());
        for (char c : text.toCharArray()) {
            if (c < 32) {
                b.append(' ');
            } else if (WIN_ANSI.newEncoder().canEncode(c)) {
                b.append(c);
            } else {
                b.append('?');
            }
        }
        return b.toString();
    }

    /** A PDF string literal body: WinAnsi bytes, with \\ ( ) escaped and bytes above 126 as octal. */
    private static String escape(String text) {
        StringBuilder b = new StringBuilder();
        for (byte raw : printable(text).getBytes(WIN_ANSI)) {
            int c = raw & 0xFF;
            if (c == '(' || c == ')' || c == '\\') {
                b.append('\\').append((char) c);
            } else if (c > 126) {
                b.append('\\').append(String.format(Locale.ROOT, "%03o", c));
            } else {
                b.append((char) c);
            }
        }
        return b.toString();
    }

    private static String num(double v) {
        String s = String.format(Locale.ROOT, "%.2f", v);
        s = s.contains(".") ? s.replaceAll("0+$", "").replaceAll("\\.$", "") : s;
        return s.equals("-0") ? "0" : s;
    }
}
