package com.arrheniq.results;

import org.jspecify.annotations.Nullable;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.Serial;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;
import javax.xml.stream.XMLInputFactory;
import javax.xml.stream.XMLStreamConstants;
import javax.xml.stream.XMLStreamException;
import javax.xml.stream.XMLStreamReader;

/**
 * A table read from an import file (URS-RES-007): the header row and the data rows as text, cells trimmed, blank
 * rows left out. Pure.
 *
 * <p><b>CSV</b> (RFC 4180): UTF-8 (a BOM is skipped; anything else is refused), comma or semicolon (the one in the
 * header row; Excel uses semicolons where the decimal separator is a comma, so there a decimal comma in a number,
 * {@code 98,7}, is read as {@code 98.7}), quoted fields with doubled quotes and line breaks.
 *
 * <p><b>XLSX</b>: the first worksheet; shared, inline and formula-result strings, numbers (as the shortest
 * decimal that gives back Excel's double, so 98.7 stays 98.7) and booleans; dates stored as serial numbers are
 * converted where the column is a date column. DTDs are refused and entries are size-limited (no XXE, no zip bomb).
 * Formulas aren't calculated: their cached value is read.
 */
public record ImportTable(List<String> headers, List<Row> rows) {

    /** A data row: its number in the file (header = 1) and its cells. */
    public record Row(int line, List<String> cells) {

        public String get(int column) {
            return column < 0 || column >= cells.size() ? "" : cells.get(column);
        }
    }

    public static final int MAX_ROWS = 2000;
    private static final char BOM = (char) 0xFEFF;
    private static final long MAX_ENTRY_BYTES = 20L * 1024 * 1024;
    private static final Pattern DECIMAL_COMMA = Pattern.compile("[-+]?\\d+,\\d+");
    /** Excel's day 0 (1900 date system, with its 1900 leap-year bug folded in). */
    private static final LocalDate EXCEL_EPOCH = LocalDate.of(1899, 12, 30);

    /** Why a file can't be read. */
    public static final class FormatException extends Exception {
        @Serial
        private static final long serialVersionUID = 1L;

        public FormatException(String message) {
            super(message);
        }
    }

    /** The index of a header (case and spaces ignored), or -1. */
    public int column(String header) {
        String want = normal(header);
        for (int i = 0; i < headers.size(); i++) {
            if (normal(headers.get(i)).equals(want)) {
                return i;
            }
        }
        return -1;
    }

    private static String normal(String s) {
        return s.replaceAll("\\s+", " ").trim().toLowerCase(Locale.ROOT);
    }

    /** Reads a file by its name: .csv or .xlsx. */
    public static ImportTable read(String fileName, byte[] content, List<String> dateHeaders) throws FormatException {
        String name = fileName.toLowerCase(Locale.ROOT);
        if (name.endsWith(".csv") || name.endsWith(".txt")) {
            return csv(content);
        }
        if (name.endsWith(".xlsx")) {
            return xlsx(content, dateHeaders);
        }
        throw new FormatException("only .csv and .xlsx files can be imported");
    }

    // ------------------------------------------------------------------ CSV

    public static ImportTable csv(byte[] content) throws FormatException {
        String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(java.nio.ByteBuffer.wrap(content)).toString();
        } catch (CharacterCodingException e) {
            throw new FormatException("the file isn't UTF-8 text: save it as “CSV UTF-8”");
        }
        if (text.startsWith("﻿")) {
            text = text.substring(1);
        }
        int firstBreak = text.indexOf('\n');
        String headerLine = firstBreak < 0 ? text : text.substring(0, firstBreak);
        char delimiter = count(headerLine, ';') > count(headerLine, ',') ? ';' : ',';
        List<List<String>> records = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        List<String> record = new ArrayList<>();
        StringBuilder field = new StringBuilder();
        boolean quoted = false;
        boolean wasQuoted = false;
        int line = 1;
        int recordLine = 1;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (quoted) {
                if (c == '"') {
                    if (i + 1 < text.length() && text.charAt(i + 1) == '"') {
                        field.append('"');
                        i++;
                    } else {
                        quoted = false;
                    }
                } else {
                    if (c == '\n') {
                        line++;
                    }
                    field.append(c);
                }
            } else if (c == '"' && field.isEmpty()) {
                quoted = true;
                wasQuoted = true;
            } else if (c == delimiter) {
                record.add(cell(field, wasQuoted, delimiter));
                field.setLength(0);
                wasQuoted = false;
            } else if (c == '\n' || c == '\r') {
                if (c == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                }
                record.add(cell(field, wasQuoted, delimiter));
                field.setLength(0);
                wasQuoted = false;
                records.add(record);
                lines.add(recordLine);
                record = new ArrayList<>();
                line++;
                recordLine = line;
            } else {
                field.append(c);
            }
        }
        if (quoted) {
            throw new FormatException("line " + recordLine + ": a quoted field isn't closed");
        }
        if (!field.isEmpty() || !record.isEmpty()) {
            record.add(cell(field, wasQuoted, delimiter));
            records.add(record);
            lines.add(recordLine);
        }
        return table(records, lines);
    }

    private static String cell(StringBuilder field, boolean quoted, char delimiter) {
        String s = quoted ? field.toString() : field.toString().trim();
        s = s.trim();
        if (delimiter == ';' && DECIMAL_COMMA.matcher(s).matches()) {
            s = s.replace(',', '.');
        }
        return s;
    }

    private static int count(String s, char c) {
        int n = 0;
        for (int i = 0; i < s.length(); i++) {
            if (s.charAt(i) == c) {
                n++;
            }
        }
        return n;
    }

    // ------------------------------------------------------------------ XLSX

    public static ImportTable xlsx(byte[] content, List<String> dateHeaders) throws FormatException {
        Map<String, byte[]> parts = new HashMap<>();
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(content))) {
            ZipEntry e;
            while ((e = zip.getNextEntry()) != null) {
                String name = e.getName();
                if (name.equals("xl/workbook.xml") || name.equals("xl/_rels/workbook.xml.rels")
                        || name.equals("xl/sharedStrings.xml") || name.startsWith("xl/worksheets/sheet")) {
                    parts.put(name, readLimited(zip));
                }
            }
        } catch (IOException e) {
            throw new FormatException("the file isn't a valid .xlsx workbook");
        }
        if (!parts.containsKey("xl/workbook.xml")) {
            throw new FormatException("the file isn't a valid .xlsx workbook");
        }
        try {
            String sheet = firstSheet(parts);
            byte[] sheetXml = parts.get(sheet);
            if (sheetXml == null) {
                throw new FormatException("the workbook's first sheet is missing");
            }
            byte[] sharedXml = parts.get("xl/sharedStrings.xml");
            List<String> shared = sharedXml == null ? List.of() : sharedStrings(sharedXml);
            return sheet(sheetXml, shared, dateHeaders);
        } catch (XMLStreamException e) {
            throw new FormatException("the workbook can't be read: " + e.getMessage());
        }
    }

    private static byte[] readLimited(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = in.read(buf)) > 0) {
            total += n;
            if (total > MAX_ENTRY_BYTES) {
                throw new IOException("too large");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    private static XMLStreamReader xml(byte[] bytes) throws XMLStreamException {
        XMLInputFactory f = XMLInputFactory.newFactory();
        f.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        f.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        f.setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, false);
        return f.createXMLStreamReader(new ByteArrayInputStream(bytes));
    }

    /** The part name of the first sheet in the workbook's order. */
    private static String firstSheet(Map<String, byte[]> parts) throws XMLStreamException {
        String relId = null;
        XMLStreamReader r = xml(parts.get("xl/workbook.xml"));
        while (r.hasNext() && relId == null) {
            if (r.next() == XMLStreamConstants.START_ELEMENT && r.getLocalName().equals("sheet")) {
                relId = attribute(r, "r:id");
            }
        }
        byte[] rels = parts.get("xl/_rels/workbook.xml.rels");
        if (relId != null && rels != null) {
            XMLStreamReader x = xml(rels);
            while (x.hasNext()) {
                if (x.next() == XMLStreamConstants.START_ELEMENT && x.getLocalName().equals("Relationship")
                        && relId.equals(attribute(x, "Id"))) {
                    String target = attribute(x, "Target");
                    if (target != null) {
                        return target.startsWith("/") ? target.substring(1) : "xl/" + target;
                    }
                }
            }
        }
        return "xl/worksheets/sheet1.xml";
    }

    private static @Nullable String attribute(XMLStreamReader r, String name) {
        for (int i = 0; i < r.getAttributeCount(); i++) {
            String local = r.getAttributeLocalName(i);
            String prefix = r.getAttributePrefix(i);
            String full = prefix == null || prefix.isEmpty() ? local : prefix + ":" + local;
            if (full.equals(name)) {
                return r.getAttributeValue(i);
            }
        }
        return null;
    }

    private static List<String> sharedStrings(byte[] bytes) throws XMLStreamException {
        List<String> out = new ArrayList<>();
        XMLStreamReader r = xml(bytes);
        StringBuilder current = null;
        boolean inText = false;
        boolean inPhonetic = false;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "si" -> current = new StringBuilder();
                    case "t" -> inText = !inPhonetic;
                    case "rPh" -> inPhonetic = true;
                    default -> { }
                }
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                switch (r.getLocalName()) {
                    case "si" -> out.add(current == null ? "" : current.toString());
                    case "t" -> inText = false;
                    case "rPh" -> inPhonetic = false;
                    default -> { }
                }
            } else if (inText && current != null
                    && (ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA)) {
                current.append(r.getText());
            }
        }
        return out;
    }

    private static ImportTable sheet(byte[] bytes, List<String> shared, List<String> dateHeaders)
            throws XMLStreamException, FormatException {
        List<List<String>> records = new ArrayList<>();
        List<Integer> lines = new ArrayList<>();
        List<Boolean> numericCells = new ArrayList<>();
        List<List<Boolean>> numeric = new ArrayList<>();
        XMLStreamReader r = xml(bytes);
        List<String> row = null;
        int rowNo = 0;
        int col = 0;
        String type = null;
        StringBuilder value = new StringBuilder();
        boolean inValue = false;
        while (r.hasNext()) {
            int ev = r.next();
            if (ev == XMLStreamConstants.START_ELEMENT) {
                switch (r.getLocalName()) {
                    case "row" -> {
                        String no = attribute(r, "r");
                        rowNo = no == null ? rowNo + 1 : Integer.parseInt(no);
                        row = new ArrayList<>();
                        numericCells = new ArrayList<>();
                        col = 0;
                    }
                    case "c" -> {
                        String ref = attribute(r, "r");
                        if (ref != null) {
                            col = columnIndex(ref);
                        }
                        type = attribute(r, "t");
                        value.setLength(0);
                    }
                    case "v", "t" -> inValue = true;
                    default -> { }
                }
            } else if (ev == XMLStreamConstants.END_ELEMENT) {
                switch (r.getLocalName()) {
                    case "v", "t" -> inValue = false;
                    case "c" -> {
                        if (row != null) {
                            while (row.size() < col) {
                                row.add("");
                                numericCells.add(false);
                            }
                            boolean isNumber = type == null || type.equals("n");
                            row.add(cellValue(type, value.toString(), shared));
                            numericCells.add(isNumber && !value.isEmpty());
                            col++;
                        }
                    }
                    case "row" -> {
                        if (row != null) {
                            records.add(row);
                            lines.add(rowNo);
                            numeric.add(numericCells);
                            if (records.size() > MAX_ROWS + 1) {
                                throw new FormatException("at most " + MAX_ROWS + " rows can be imported at a time");
                            }
                        }
                        row = null;
                    }
                    default -> { }
                }
            } else if (inValue && (ev == XMLStreamConstants.CHARACTERS || ev == XMLStreamConstants.CDATA)) {
                value.append(r.getText());
            }
        }
        // dates entered in Excel are serial numbers: convert them in the date columns
        if (!records.isEmpty()) {
            List<String> header = records.getFirst();
            for (int c = 0; c < header.size(); c++) {
                String h = normal(header.get(c));
                if (dateHeaders.stream().map(ImportTable::normal).noneMatch(h::equals)) {
                    continue;
                }
                for (int i = 1; i < records.size(); i++) {
                    List<String> cells = records.get(i);
                    List<Boolean> isNumber = numeric.get(i);
                    if (c < cells.size() && isNumber.get(c) && cells.get(c).matches("\\d+(\\.\\d+)?")) {
                        long days = new BigDecimal(cells.get(c)).longValue();
                        cells.set(c, EXCEL_EPOCH.plusDays(days).toString());
                    }
                }
            }
        }
        return table(records, lines);
    }

    private static String cellValue(@Nullable String type, String raw, List<String> shared) {
        String v = raw.trim();
        if (type == null || type.equals("n")) {
            if (v.isEmpty()) {
                return "";
            }
            try {
                // the shortest decimal that gives back the stored double: 98.70000000000000284 → 98.7
                BigDecimal d = BigDecimal.valueOf(Double.parseDouble(v)).stripTrailingZeros();
                return d.toPlainString();                 // 1E+2 → "100"
            } catch (NumberFormatException e) {
                return v;
            }
        }
        return switch (type) {
            case "s" -> {
                try {
                    int i = Integer.parseInt(v);
                    yield i >= 0 && i < shared.size() ? shared.get(i).trim() : "";
                } catch (NumberFormatException e) {
                    yield "";
                }
            }
            case "b" -> v.equals("1") ? "TRUE" : "FALSE";
            default -> raw.trim();          // inlineStr, str (formula result), e (error)
        };
    }

    /** "C12" → 2. */
    static int columnIndex(String ref) {
        int n = 0;
        for (int i = 0; i < ref.length() && Character.isLetter(ref.charAt(i)); i++) {
            n = n * 26 + (Character.toUpperCase(ref.charAt(i)) - 'A' + 1);
        }
        return n - 1;
    }

    // ------------------------------------------------------------------ common

    private static ImportTable table(List<List<String>> records, List<Integer> lines) throws FormatException {
        int first = -1;
        for (int i = 0; i < records.size(); i++) {
            if (hasContent(records.get(i))) {
                first = i;
                break;
            }
        }
        if (first < 0) {
            throw new FormatException("the file is empty");
        }
        List<String> headers = records.get(first).stream().map(String::trim).toList();
        List<Row> rows = new ArrayList<>();
        for (int i = first + 1; i < records.size(); i++) {
            if (hasContent(records.get(i))) {
                rows.add(new Row(lines.get(i), List.copyOf(records.get(i))));
            }
        }
        if (rows.size() > MAX_ROWS) {
            throw new FormatException("at most " + MAX_ROWS + " rows can be imported at a time");
        }
        return new ImportTable(headers, rows);
    }

    private static boolean hasContent(List<String> cells) {
        for (String c : cells) {
            if (!c.isBlank()) {
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ writing templates

    /** A CSV file (UTF-8 with BOM so Excel opens it as UTF-8, CRLF, fields quoted where needed). */
    public static byte[] writeCsv(List<String> headers, List<List<String>> rows) {
        StringBuilder b = new StringBuilder("﻿");
        List<List<String>> all = new ArrayList<>();
        all.add(headers);
        all.addAll(rows);
        for (List<String> r : all) {
            for (int i = 0; i < r.size(); i++) {
                if (i > 0) {
                    b.append(',');
                }
                String v = r.get(i);
                boolean quote = v.contains(",") || v.contains("\"") || v.contains("\n") || v.contains("\r")
                        || v.contains(";") || v.startsWith("=") || v.startsWith("+") || v.startsWith("-")
                        || v.startsWith("@");
                if (v.startsWith("=") || v.startsWith("+") || v.startsWith("@")) {
                    v = "'" + v;            // never a formula in Excel (CSV injection)
                }
                b.append(quote ? "\"" + v.replace("\"", "\"\"") + "\"" : v);
            }
            b.append("\r\n");
        }
        return b.toString().getBytes(StandardCharsets.UTF_8);
    }

    /**
     * A one-sheet XLSX workbook, every cell an inline string (so “<LOQ”, “0.50” and lot numbers stay as typed),
     * the header row bold and frozen. Deterministic: fixed entry times.
     */
    public static byte[] writeXlsx(String sheetName, List<String> headers, List<List<String>> rows) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            entry(zip, "[Content_Types].xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">\
                    <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>\
                    <Default Extension="xml" ContentType="application/xml"/>\
                    <Override PartName="/xl/workbook.xml" \
                    ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>\
                    <Override PartName="/xl/worksheets/sheet1.xml" \
                    ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>\
                    <Override PartName="/xl/styles.xml" \
                    ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>\
                    </Types>""");
            entry(zip, "_rels/.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" \
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" \
                    Target="xl/workbook.xml"/></Relationships>""");
            entry(zip, "xl/workbook.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" \
                    xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">\
                    <sheets><sheet name="%s" sheetId="1" r:id="rId1"/></sheets></workbook>"""
                    .formatted(escape(sheetName)));
            entry(zip, "xl/_rels/workbook.xml.rels", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">\
                    <Relationship Id="rId1" \
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" \
                    Target="worksheets/sheet1.xml"/>\
                    <Relationship Id="rId2" \
                    Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" \
                    Target="styles.xml"/></Relationships>""");
            entry(zip, "xl/styles.xml", """
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\
                    <numFmts count="1"><numFmt numFmtId="164" formatCode="@"/></numFmts>\
                    <fonts count="2"><font><sz val="11"/><name val="Calibri"/></font>\
                    <font><b/><sz val="11"/><name val="Calibri"/></font></fonts>\
                    <fills count="2"><fill><patternFill patternType="none"/></fill>\
                    <fill><patternFill patternType="gray125"/></fill></fills>\
                    <borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>\
                    <cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>\
                    <cellXfs count="2"><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" \
                    applyNumberFormat="1"/><xf numFmtId="164" fontId="1" fillId="0" borderId="0" xfId="0" \
                    applyFont="1" applyNumberFormat="1"/></cellXfs>\
                    <cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles>\
                    </styleSheet>""");
            StringBuilder sheet = new StringBuilder("""
                    <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
                    <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">\
                    <sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" activePane="bottomLeft" \
                    state="frozen"/></sheetView></sheetViews>""");
            sheet.append("<cols><col min=\"1\" max=\"").append(Math.max(1, headers.size()))
                    .append("\" width=\"16\" style=\"0\" customWidth=\"1\"/></cols><sheetData>");
            List<List<String>> all = new ArrayList<>();
            all.add(headers);
            all.addAll(rows);
            for (int r = 0; r < all.size(); r++) {
                sheet.append("<row r=\"").append(r + 1).append("\">");
                List<String> cells = all.get(r);
                for (int c = 0; c < cells.size(); c++) {
                    sheet.append("<c r=\"").append(columnName(c)).append(r + 1).append("\" s=\"")
                            .append(r == 0 ? 1 : 0).append("\" t=\"inlineStr\"><is><t xml:space=\"preserve\">")
                            .append(escape(cells.get(c))).append("</t></is></c>");
                }
                sheet.append("</row>");
            }
            sheet.append("</sheetData></worksheet>");
            entry(zip, "xl/worksheets/sheet1.xml", sheet.toString());
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return out.toByteArray();
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        ZipEntry e = new ZipEntry(name);
        e.setTime(315532800000L);           // 1980-01-01: the same template gives the same bytes
        zip.putNextEntry(e);
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    /** 0 → "A", 26 → "AA". */
    static String columnName(int index) {
        StringBuilder b = new StringBuilder();
        int n = index + 1;
        while (n > 0) {
            int rem = (n - 1) % 26;
            b.insert(0, (char) ('A' + rem));
            n = (n - 1) / 26;
        }
        return b.toString();
    }

    private static String escape(String s) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> b.append("&amp;");
                case '<' -> b.append("&lt;");
                case '>' -> b.append("&gt;");
                case '"' -> b.append("&quot;");
                default -> {
                    if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                        continue;           // not allowed in XML 1.0
                    }
                    b.append(c);
                }
            }
        }
        return b.toString();
    }
}
