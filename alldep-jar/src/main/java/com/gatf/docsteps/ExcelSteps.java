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

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.SpreadsheetVersion;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.FormulaEvaluator;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.ss.util.AreaReference;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;

/**
 * Δ194: Excel cells, ranges and tables with Apache POI (.xlsx, .xlsm, .xls). Cells read as the text Excel shows
 * (formulas evaluated, number formats applied). Written values that look like plain numbers become numeric cells;
 * everything else is written as text, never as a formula, so data from a PDF or an email cannot inject one.
 */
public final class ExcelSteps {

    /** Upper bound on the cells one read returns, so a stray whole-column range cannot exhaust memory. */
    public static final int MAX_CELLS = 1_000_000;

    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]{0,14})(\\.[0-9]{1,15})?");

    private ExcelSteps() {}

    /** The text of one cell ("" when empty). */
    public static String readCell(Path file, String sheet, String ref) throws IOException {
        try (Workbook wb = open(file)) {
            Sheet sh = sheet(wb, sheet, file);
            Fmt f = new Fmt(wb);
            CellReference c = new CellReference(ref.trim());
            Row r = sh.getRow(c.getRow());
            return text(r == null ? null : r.getCell(c.getCol()), f);
        }
    }

    /** The rows of a range, top to bottom, each a list of cell texts left to right. */
    public static List<List<String>> readRange(Path file, String sheet, String ref) throws IOException {
        try (Workbook wb = open(file)) {
            Sheet sh = sheet(wb, sheet, file);
            Fmt f = new Fmt(wb);
            int[] a = area(wb, ref);
            List<List<String>> out = new ArrayList<List<String>>();
            for (int ri = a[0]; ri <= a[2]; ri++) {
                Row r = sh.getRow(ri);
                List<String> row = new ArrayList<String>();
                for (int ci = a[1]; ci <= a[3]; ci++) row.add(text(r == null ? null : r.getCell(ci), f));
                out.add(row);
            }
            return out;
        }
    }

    /**
     * A table: the first row of the range (or of the sheet's used area when {@code ref} is empty) holds the
     * headers; every later row that is not blank becomes a map header → text, in column order. A blank header
     * becomes {@code _cN} (N = 1-based column in the table); a repeated one gets {@code _2}, {@code _3}, ….
     */
    public static List<Map<String, String>> readTable(Path file, String sheet, String ref) throws IOException {
        try (Workbook wb = open(file)) {
            Sheet sh = sheet(wb, sheet, file);
            Fmt f = new Fmt(wb);
            int[] a;
            if (ref == null || ref.trim().isEmpty()) {
                int first = sh.getFirstRowNum(), last = sh.getLastRowNum();
                int minC = Integer.MAX_VALUE, maxC = -1;
                for (int ri = Math.max(first, 0); ri <= last; ri++) {
                    Row r = sh.getRow(ri);
                    if (r == null || r.getFirstCellNum() < 0) continue;
                    minC = Math.min(minC, r.getFirstCellNum());
                    maxC = Math.max(maxC, r.getLastCellNum() - 1);
                }
                if (maxC < 0) return new ArrayList<Map<String, String>>();
                while (first <= last && blank(sh.getRow(first), minC, maxC, f)) first++;
                a = new int[] {first, minC, last, maxC};
                limit(a);
            } else {
                a = area(wb, ref);
            }
            List<String> headers = new ArrayList<String>();
            Row hr = sh.getRow(a[0]);
            java.util.Set<String> seen = new java.util.HashSet<String>();
            for (int ci = a[1]; ci <= a[3]; ci++) {
                String h = text(hr == null ? null : hr.getCell(ci), f).trim();
                if (h.isEmpty()) h = "_c" + (ci - a[1] + 1);
                String u = h;
                for (int k = 2; !seen.add(u); k++) u = h + "_" + k;
                headers.add(u);
            }
            List<Map<String, String>> out = new ArrayList<Map<String, String>>();
            for (int ri = a[0] + 1; ri <= a[2]; ri++) {
                Row r = sh.getRow(ri);
                if (blank(r, a[1], a[3], f)) continue;
                Map<String, String> m = new LinkedHashMap<String, String>();
                for (int ci = a[1]; ci <= a[3]; ci++) m.put(headers.get(ci - a[1]), text(r.getCell(ci), f));
                out.add(m);
            }
            return out;
        }
    }

    /** Write one value to one cell; creates the workbook / sheet when missing. */
    public static void writeCell(Path file, String sheet, String ref, Object value) throws IOException {
        List<List<Object>> rows = new ArrayList<List<Object>>();
        List<Object> one = new ArrayList<Object>();
        one.add(value);
        rows.add(one);
        write(file, sheet, ref, rows);
    }

    /**
     * Write rows starting at the top-left cell of {@code ref}. {@code input} is a list of rows (each a list or a
     * single value), or one row as a list of values.
     */
    public static int[] writeRange(Path file, String sheet, String ref, Object input) throws IOException {
        List<List<Object>> rows = new ArrayList<List<Object>>();
        Collection<?> c = asCollection(input, "range");
        boolean nested = false;
        for (Object o : c) {
            if (o instanceof Map) throw new IllegalArgumentException("range needs rows as lists; got rows as maps: use table … from to write them with a header row");
            if (o instanceof Collection || (o != null && o.getClass().isArray())) nested = true;
        }
        if (nested) {
            for (Object o : c) {
                Collection<?> row = o == null ? new ArrayList<Object>() : asCollection(o, "range row");
                for (Object v : row) if (v instanceof Map || v instanceof Collection) throw new IllegalArgumentException("range rows must hold plain values; got a nested " + (v instanceof Map ? "map (a list of tables? pick one with index N, and write it with table … from)" : "list"));
                rows.add(new ArrayList<Object>(row));
            }
        } else {
            rows.add(new ArrayList<Object>(c));
        }
        write(file, sheet, ref, rows);
        int w = 0;
        for (List<Object> r : rows) w = Math.max(w, r.size());
        return new int[] {rows.size(), w};
    }

    /**
     * Write a table at the top-left cell of {@code ref}: a header row (every key, in order of first appearance) and
     * one row per map. {@code input} is a list of maps or one map.
     */
    public static int[] writeTable(Path file, String sheet, String ref, Object input) throws IOException {
        List<Map<?, ?>> maps = new ArrayList<Map<?, ?>>();
        if (input instanceof Map) {
            maps.add((Map<?, ?>) input);
        } else {
            for (Object o : asCollection(input, "table")) {
                if (o instanceof Map) maps.add((Map<?, ?>) o);
                else if (o instanceof Collection) throw new IllegalArgumentException("table needs a list of rows (maps); got a list of tables: pick one, e.g. pdf tables … index 0");
                else throw new IllegalArgumentException("table needs a list of rows (maps); got a list holding " + (o == null ? "null" : o.getClass().getSimpleName()));
            }
        }
        LinkedHashSet<Object> keys = new LinkedHashSet<Object>();
        for (Map<?, ?> m : maps) keys.addAll(m.keySet());
        List<List<Object>> rows = new ArrayList<List<Object>>();
        rows.add(new ArrayList<Object>(keys));
        for (Map<?, ?> m : maps) {
            List<Object> r = new ArrayList<Object>();
            for (Object k : keys) r.add(m.get(k));
            rows.add(r);
        }
        write(file, sheet, ref, rows);
        return new int[] {maps.size(), keys.size()};
    }

    private static void write(Path file, String sheet, String ref, List<List<Object>> rows) throws IOException {
        CellReference start = new CellReference(ref.trim().split(":")[0]);
        boolean exists = Files.isRegularFile(file);
        Workbook wb;
        if (exists) {
            try (InputStream in = Files.newInputStream(file)) {
                wb = WorkbookFactory.create(in);
            }
        } else {
            String n = file.getFileName().toString().toLowerCase(Locale.ROOT);
            if (n.endsWith(".xlsx") || n.endsWith(".xlsm")) wb = new XSSFWorkbook();
            else if (n.endsWith(".xls")) wb = new HSSFWorkbook();
            else throw new IllegalArgumentException("a new workbook must end in .xlsx, .xlsm or .xls (" + file.getFileName() + ")");
        }
        try {
            Sheet sh;
            if (sheet == null || sheet.isEmpty()) {
                sh = wb.getNumberOfSheets() > 0 ? wb.getSheetAt(0) : wb.createSheet("Sheet1");
            } else {
                sh = wb.getSheet(sheet);
                String safe = org.apache.poi.ss.util.WorkbookUtil.createSafeSheetName(sheet);
                if (sh == null) sh = wb.getSheet(safe);
                if (sh == null) sh = wb.createSheet(safe);
            }
            SpreadsheetVersion v = wb.getSpreadsheetVersion();
            if (start.getRow() + rows.size() > v.getMaxRows()) throw new IllegalArgumentException("the rows do not fit in the sheet");
            for (int i = 0; i < rows.size(); i++) {
                int ri = start.getRow() + i;
                Row r = sh.getRow(ri);
                if (r == null) r = sh.createRow(ri);
                List<Object> vals = rows.get(i);
                if (start.getCol() + vals.size() > v.getMaxColumns()) throw new IllegalArgumentException("the columns do not fit in the sheet");
                for (int j = 0; j < vals.size(); j++) {
                    Cell c = r.getCell(start.getCol() + j);
                    if (c == null) c = r.createCell(start.getCol() + j);
                    set(c, vals.get(j));
                }
            }
            Path tmp = Files.createTempFile(file.getParent(), ".gatf-", ".tmp");
            try {
                try (OutputStream out = Files.newOutputStream(tmp)) {
                    wb.write(out);
                }
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(tmp);
            }
        } finally {
            wb.close();
        }
    }

    private static void set(Cell c, Object v) {
        if (v == null) {
            c.setBlank();
        } else if (v instanceof Number && !(v instanceof Double && (((Double) v).isNaN() || ((Double) v).isInfinite()))) {
            c.setCellValue(((Number) v).doubleValue());
        } else if (v instanceof Boolean) {
            c.setCellValue((Boolean) v);
        } else {
            String s = String.valueOf(v);
            if (NUMBER.matcher(s.trim()).matches()) c.setCellValue(Double.parseDouble(s.trim()));
            else c.setCellValue(s);   // text, never a formula
        }
    }

    private static Collection<?> asCollection(Object o, String what) {
        if (o instanceof Collection) return (Collection<?>) o;
        if (o != null && o.getClass().isArray()) {
            List<Object> l = new ArrayList<Object>();
            int n = java.lang.reflect.Array.getLength(o);
            for (int i = 0; i < n; i++) l.add(java.lang.reflect.Array.get(o, i));
            return l;
        }
        throw new IllegalArgumentException(what + " needs a list, got " + (o == null ? "nothing (is the variable set?)" : o.getClass().getSimpleName()));
    }

    static Workbook open(Path file) throws IOException {
        try {
            return WorkbookFactory.create(file.toFile(), null, true);
        } catch (org.apache.poi.EmptyFileException | org.apache.poi.openxml4j.exceptions.NotOfficeXmlFileException | org.apache.poi.poifs.filesystem.NotOLE2FileException e) {
            throw new IllegalArgumentException(file.getFileName() + " is not an Excel workbook");
        } catch (IOException e) {
            throw new IllegalArgumentException(file.getFileName() + " is not a readable Excel workbook (" + e.getMessage() + ")");
        }
    }

    private static Sheet sheet(Workbook wb, String name, Path file) {
        if (name == null || name.isEmpty()) {
            if (wb.getNumberOfSheets() == 0) throw new IllegalArgumentException(file.getFileName() + " has no sheets");
            return wb.getSheetAt(0);
        }
        Sheet s = wb.getSheet(name);
        if (s == null) s = wb.getSheet(org.apache.poi.ss.util.WorkbookUtil.createSafeSheetName(name));   // as write names it
        if (s == null) {
            List<String> names = new ArrayList<String>();
            for (int i = 0; i < wb.getNumberOfSheets(); i++) names.add(wb.getSheetName(i));
            throw new IllegalArgumentException("no sheet '" + name + "' in " + file.getFileName() + " (sheets: " + String.join(", ", names) + ")");
        }
        return s;
    }

    /** {first row, first col, last row, last col}, 0-based. */
    private static int[] area(Workbook wb, String ref) {
        String r = ref.trim();
        int[] a;
        if (r.indexOf(':') < 0) {
            CellReference c = new CellReference(r);
            a = new int[] {c.getRow(), c.getCol(), c.getRow(), c.getCol()};
        } else {
            AreaReference ar = new AreaReference(r, wb.getSpreadsheetVersion());
            CellReference f = ar.getFirstCell(), l = ar.getLastCell();
            a = new int[] {Math.min(f.getRow(), l.getRow()), Math.min(f.getCol(), l.getCol()), Math.max(f.getRow(), l.getRow()), Math.max(f.getCol(), l.getCol())};
        }
        limit(a);
        return a;
    }

    private static void limit(int[] a) {
        long cells = (long) (a[2] - a[0] + 1) * (a[3] - a[1] + 1);
        if (cells > MAX_CELLS) throw new IllegalArgumentException("range has " + cells + " cells; at most " + MAX_CELLS + " are read at once");
    }

    private static boolean blank(Row r, int c0, int c1, Fmt wb) {
        if (r == null) return true;
        for (int ci = c0; ci <= c1; ci++) if (!text(r.getCell(ci), wb).trim().isEmpty()) return false;
        return true;
    }

    /** Cell text with one formatter and evaluator per workbook. */
    private static final class Fmt {
        final DataFormatter df = new DataFormatter(Locale.ROOT);
        final FormulaEvaluator ev;
        Fmt(Workbook wb) {
            ev = wb.getCreationHelper().createFormulaEvaluator();
        }
    }

    private static String text(Cell c, Fmt f) {
        if (c == null) return "";
        try {
            return f.df.formatCellValue(c, f.ev);
        } catch (RuntimeException e) {
            // a formula POI cannot evaluate: show its cached value
            return f.df.formatCellValue(c);
        }
    }
}
