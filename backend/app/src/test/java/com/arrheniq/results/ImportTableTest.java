package com.arrheniq.results;

import com.arrheniq.testsupport.Requirement;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** URS-RES-007: reading CSV and XLSX import files and writing the templates. */
@Requirement("URS-RES-007")
class ImportTableTest {

    private static ImportTable csv(String text) throws ImportTable.FormatException {
        return ImportTable.csv(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void csvWithCommasQuotesAndBlankLines() throws Exception {
        ImportTable t = csv("﻿Study,Time point,Note\r\nP-1,3M,\"a, \"\"b\"\"\nc\"\r\n\r\n P-2 ,6M,\n");
        assertEquals(List.of("Study", "Time point", "Note"), t.headers());
        assertEquals(2, t.rows().size());
        assertEquals("a, \"b\"\nc", t.rows().get(0).get(2));
        assertEquals("P-2", t.rows().get(1).get(0), "trimmed");
        assertEquals(5, t.rows().get(1).line(), "the line in the file");
        assertEquals("", t.rows().get(1).get(7), "a missing cell is blank");
        assertEquals(1, t.column("time  POINT"), "headers match ignoring case and spaces");
    }

    @Test
    void semicolonCsvReadsDecimalCommas() throws Exception {
        ImportTable t = csv("Study;Replicate 1;Replicate 2\nP-1;98,7;<0,05\n");
        assertEquals("98.7", t.rows().getFirst().get(1));
        assertEquals("<0,05", t.rows().getFirst().get(2), "only plain numbers are converted");
        assertEquals("1,5", csv("Study,Note\nP-1,\"1,5\"\n").rows().getFirst().get(1), "comma CSV: kept");
    }

    @Test
    void badFilesAreRefused() {
        assertThrows(ImportTable.FormatException.class, () -> ImportTable.csv(new byte[] {(byte) 0xff, 0x41}));
        assertThrows(ImportTable.FormatException.class, () -> csv("Study,Note\nP-1,\"open\n"));
        assertThrows(ImportTable.FormatException.class, () -> csv("\n\n"));
        assertThrows(ImportTable.FormatException.class, () -> ImportTable.read("a.pdf", new byte[] {1}, List.of()));
        assertThrows(ImportTable.FormatException.class, () -> ImportTable.read("a.xlsx", new byte[] {1, 2}, List.of()));
        StringBuilder many = new StringBuilder("Study\n");
        for (int i = 0; i <= ImportTable.MAX_ROWS; i++) {
            many.append("P-").append(i).append('\n');
        }
        assertThrows(ImportTable.FormatException.class, () -> csv(many.toString()));
    }

    @Test
    void theXlsxTemplateReadsBackAsWritten() throws Exception {
        List<String> headers = List.of("Study", "Replicate 1", "Note");
        List<List<String>> rows = List.of(List.of("P-1", "<LOQ", "a & <b>"), List.of("P-2", "0.50", ""));
        byte[] xlsx = ImportTable.writeXlsx("Results", headers, rows);
        assertArrayEquals(xlsx, ImportTable.writeXlsx("Results", headers, rows), "deterministic");
        ImportTable t = ImportTable.read("t.xlsx", xlsx, List.of());
        assertEquals(headers, t.headers());
        assertEquals(List.of("P-1", "<LOQ", "a & <b>"), t.rows().get(0).cells());
        assertEquals("0.50", t.rows().get(1).get(1), "text cells keep trailing zeros");
    }

    /** A workbook as Excel writes it: shared strings, numbers as doubles, a date as a serial number, gaps. */
    @Test
    void excelNumbersDatesAndSharedStrings() throws Exception {
        byte[] xlsx = zip(
                "xl/workbook.xml", """
                        <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                         xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
                        <sheets><sheet name="Results" sheetId="1" r:id="rId3"/></sheets></workbook>""",
                "xl/_rels/workbook.xml.rels", """
                        <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
                        <Relationship Id="rId3" Type="worksheet" Target="worksheets/sheet7.xml"/></Relationships>""",
                "xl/sharedStrings.xml", """
                        <sst xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
                        <si><t>Study</t></si><si><t>Replicate 1</t></si><si><t>Test date</t></si>
                        <si><r><t>P-</t></r><r><t>1</t></r></si></sst>""",
                "xl/worksheets/sheet7.xml", """
                        <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>
                        <row r="1"><c r="A1" t="s"><v>0</v></c><c r="B1" t="s"><v>1</v></c>
                        <c r="D1" t="s"><v>2</v></c></row>
                        <row r="3"><c r="A3" t="s"><v>3</v></c><c r="B3"><v>98.700000000000003</v></c>
                        <c r="D3" s="1"><v>46353</v></c></row>
                        </sheetData></worksheet>""");
        ImportTable t = ImportTable.read("x.xlsx", xlsx, List.of("Test date"));
        assertEquals(List.of("Study", "Replicate 1", "", "Test date"), t.headers());
        assertEquals(List.of("P-1", "98.7", "", "2026-11-27"), t.rows().getFirst().cells());
        assertEquals(3, t.rows().getFirst().line());
    }

    @Test
    void xmlEntitiesAreRefused() throws Exception {
        byte[] xlsx = zip("xl/workbook.xml", """
                <?xml version="1.0"?><!DOCTYPE x [<!ENTITY e SYSTEM "file:///etc/passwd">]>
                <workbook><sheets><sheet name="&e;" r:id="rId1"/></sheets></workbook>""",
                "xl/worksheets/sheet1.xml", "<worksheet><sheetData/></worksheet>");
        assertThrows(ImportTable.FormatException.class, () -> ImportTable.read("x.xlsx", xlsx, List.of()));
    }

    @Test
    void csvTemplatesOpenInExcel() {
        String csv = new String(ImportTable.writeCsv(List.of("Study", "Note"),
                List.of(List.of("P-1", "=HYPERLINK(1)"), List.of("P-2", "a,b"))), StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("﻿Study,Note\r\n"), csv);
        assertTrue(csv.contains("P-1,\"'=HYPERLINK(1)\"\r\n") && csv.contains("P-2,\"a,b\"\r\n"), csv);
    }

    private static byte[] zip(String... nameAndContent) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(out)) {
            for (int i = 0; i < nameAndContent.length; i += 2) {
                zip.putNextEntry(new ZipEntry(nameAndContent[i]));
                zip.write(nameAndContent[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return out.toByteArray();
    }
}
