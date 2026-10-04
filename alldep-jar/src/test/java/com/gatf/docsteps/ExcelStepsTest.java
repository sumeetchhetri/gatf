/*
    Copyright 2013-2026, Sumeet Chhetri

    Licensed under the Apache License, Version 2.0 (the "License");
    you may not use this file except in compliance with the License.
    You may obtain a copy of the License at

    http://www.apache.org/licenses/LICENSE-2.0

    Unless required by applicable law or agreed to in writing, software
    distributed under the License is distributed on an "AS IS" BASIS,
    WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
    See the License for the specific language governing permissions and
    limitations under the License.
*/
package com.gatf.docsteps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ194: Excel cells, ranges and tables (POI) — R1 on real workbooks. */
class ExcelStepsTest {

    @TempDir
    Path tmp;

    private Path prices() throws Exception {
        Path f = tmp.resolve("prices.xlsx");
        try (Workbook wb = new XSSFWorkbook(); OutputStream out = Files.newOutputStream(f)) {
            Sheet s = wb.createSheet("Prices");
            Row h = s.createRow(1);   // the table starts on row 2, column B
            h.createCell(1).setCellValue("Item");
            h.createCell(2).setCellValue("Price");
            h.createCell(3).setCellValue("");
            h.createCell(4).setCellValue("Price");
            Row a = s.createRow(2);
            a.createCell(1).setCellValue("Widget");
            a.createCell(2).setCellValue(20);
            a.createCell(4).setCellValue("x");
            s.createRow(3);   // blank row: skipped
            Row b = s.createRow(4);
            b.createCell(1).setCellValue("Gadget");
            b.createCell(2).setCellValue(75.5);
            Row t = s.createRow(5);
            t.createCell(1).setCellValue("Total");
            t.createCell(2).setCellFormula("SUM(C3:C5)");
            wb.createSheet("Other").createRow(0).createCell(0).setCellValue("first of other");
            wb.write(out);
        }
        return f;
    }

    @Test
    void readsCellsRangesAndTables() throws Exception {
        Path f = prices();
        assertThat(ExcelSteps.readCell(f, "Prices", "B3")).isEqualTo("Widget");
        assertThat(ExcelSteps.readCell(f, "Prices", "C6")).isEqualTo("95.5");   // formula evaluated
        assertThat(ExcelSteps.readCell(f, "Prices", "Z99")).isEqualTo("");
        assertThat(ExcelSteps.readCell(f, null, "B3")).isEqualTo("Widget");     // first sheet by default
        assertThat(ExcelSteps.readCell(f, "Other", "A1")).isEqualTo("first of other");
        assertThat(ExcelSteps.readRange(f, "Prices", "B3:C5")).containsExactly(
                Arrays.asList("Widget", "20"), Arrays.asList("", ""), Arrays.asList("Gadget", "75.5"));
        assertThat(ExcelSteps.readRange(f, "Prices", "C5:B3")).hasSize(3);       // reversed corners are normalised
        List<Map<String, String>> t = ExcelSteps.readTable(f, "Prices", "");
        assertThat(t).hasSize(3);
        assertThat(t.get(0)).containsExactly(Map.entry("Item", "Widget"), Map.entry("Price", "20"), Map.entry("_c3", ""), Map.entry("Price_2", "x"));
        assertThat(t.get(2).get("Price")).isEqualTo("95.5");
        assertThat(ExcelSteps.readTable(f, "Prices", "B2:C3")).containsExactly(Map.of("Item", "Widget", "Price", "20"));
        assertThat(ExcelSteps.readTable(f, "Other", "")).isEmpty();   // a header row alone has no data rows
    }

    @Test
    void readErrorsAreClear() throws Exception {
        Path f = prices();
        assertThatThrownBy(() -> ExcelSteps.readCell(f, "Nope", "A1")).hasMessageContaining("no sheet 'Nope'").hasMessageContaining("Prices, Other");
        assertThatThrownBy(() -> ExcelSteps.readRange(f, "Prices", "A1:Z100000")).hasMessageContaining("at most");
        Path txt = Files.writeString(tmp.resolve("not.xlsx"), "plain text");
        assertThatThrownBy(() -> ExcelSteps.readCell(txt, null, "A1")).isInstanceOf(IllegalArgumentException.class);
        Path empty = Files.write(tmp.resolve("empty.xlsx"), new byte[0]);
        assertThatThrownBy(() -> ExcelSteps.readCell(empty, null, "A1")).hasMessageContaining("is not an Excel workbook");
    }

    @Test
    void writesTablesRangesAndCellsAndReadsThemBack() throws Exception {
        Path f = tmp.resolve("out/summary.xlsx");
        Files.createDirectories(f.getParent());
        Map<String, String> r1 = new LinkedHashMap<String, String>();
        r1.put("Item", "Widget");
        r1.put("Amount", "40.00");
        Map<String, Object> r2 = new LinkedHashMap<String, Object>();
        r2.put("Item", "Gadget");
        r2.put("Amount", 75.5);
        r2.put("Note", "=HYPERLINK(\"http://evil\")");
        assertThat(ExcelSteps.writeTable(f, "Summary", "B2", Arrays.asList(r1, r2))).containsExactly(2, 3);
        ExcelSteps.writeCell(f, "Summary", "F1", "checked");
        ExcelSteps.writeRange(f, "Grid", "A1", Arrays.asList(Arrays.asList("a", "1"), Arrays.asList("b", "-2.5")));
        ExcelSteps.writeRange(f, "Grid", "A5", Arrays.asList("one", "row"));
        ExcelSteps.writeRange(f, "Grid", "A7", new Object[] {new String[] {"arr", "7"}});

        List<Map<String, String>> back = ExcelSteps.readTable(f, "Summary", "B2:D4");
        assertThat(back).hasSize(2);
        assertThat(back.get(0)).containsExactly(Map.entry("Item", "Widget"), Map.entry("Amount", "40"), Map.entry("Note", ""));
        assertThat(back.get(1).get("Note")).isEqualTo("=HYPERLINK(\"http://evil\")");
        assertThat(ExcelSteps.readCell(f, "Summary", "F1")).isEqualTo("checked");
        assertThat(ExcelSteps.readRange(f, "Grid", "A1:B2")).containsExactly(Arrays.asList("a", "1"), Arrays.asList("b", "-2.5"));
        assertThat(ExcelSteps.readRange(f, "Grid", "A5:B5")).containsExactly(Arrays.asList("one", "row"));
        assertThat(ExcelSteps.readRange(f, "Grid", "A7:B7")).containsExactly(Arrays.asList("arr", "7"));
        try (Workbook wb = WorkbookFactory.create(f.toFile())) {
            Sheet s = wb.getSheet("Summary");
            assertThat(s.getRow(2).getCell(2).getCellType()).isEqualTo(CellType.NUMERIC);   // "40.00" became a number
            assertThat(s.getRow(3).getCell(3).getCellType()).isEqualTo(CellType.STRING);    // never a formula
        }
        try (var dir = Files.list(f.getParent())) {
            assertThat(dir.map(p -> p.getFileName().toString())).containsExactly("summary.xlsx");   // no temp file left
        }
    }

    @Test
    void writesLegacyXlsAndRefusesUnknownFormats() throws Exception {
        Path xls = tmp.resolve("old.xls");
        ExcelSteps.writeCell(xls, null, "A1", "legacy");
        assertThat(ExcelSteps.readCell(xls, "Sheet1", "A1")).isEqualTo("legacy");
        assertThatThrownBy(() -> ExcelSteps.writeCell(tmp.resolve("x.csv"), null, "A1", "v")).hasMessageContaining(".xlsx, .xlsm or .xls");
    }

    @Test
    void writeInputMustHaveTheRightShape() {
        Path f = tmp.resolve("s.xlsx");
        assertThatThrownBy(() -> ExcelSteps.writeTable(f, null, "A1", Arrays.asList(Arrays.asList(Map.of("a", "1")))))
                .hasMessageContaining("got a list of tables");
        assertThatThrownBy(() -> ExcelSteps.writeTable(f, null, "A1", Arrays.asList("x"))).hasMessageContaining("list holding String");
        assertThatThrownBy(() -> ExcelSteps.writeRange(f, null, "A1", "x")).hasMessageContaining("needs a list, got String");
        assertThatThrownBy(() -> ExcelSteps.writeRange(f, null, "A1", null)).hasMessageContaining("is the variable set?");
        assertThatThrownBy(() -> ExcelSteps.writeRange(f, null, "XFD1", Arrays.asList("a", "b"))).hasMessageContaining("columns do not fit");
        // verifier minor 5: maps are table rows, not range rows
        assertThatThrownBy(() -> ExcelSteps.writeRange(f, null, "A1", Arrays.asList(Map.of("a", "1")))).hasMessageContaining("use table");
        assertThatThrownBy(() -> ExcelSteps.writeRange(f, null, "A1", Arrays.asList(Arrays.asList(Map.of("a", "1"))))).hasMessageContaining("nested map");
    }

    @Test
    void unsafeSheetNamesAreTheSameSheetForReadsAndWrites() throws Exception {
        Path f = tmp.resolve("names.xlsx");
        ExcelSteps.writeCell(f, "Q4/Summary:2026[x]", "A1", "one");
        ExcelSteps.writeCell(f, "Q4/Summary:2026[x]", "A2", "two");   // the same sheet, not a duplicate
        assertThat(ExcelSteps.readRange(f, "Q4/Summary:2026[x]", "A1:A2")).containsExactly(Arrays.asList("one"), Arrays.asList("two"));
        try (Workbook wb = WorkbookFactory.create(f.toFile())) {
            assertThat(wb.getNumberOfSheets()).isEqualTo(1);
        }
    }
}
