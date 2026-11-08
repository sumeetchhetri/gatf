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
package com.gatf.executor.dataprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ187: the built-in test data providers (Inline, Random, File in its csv/xls/xlsx/json/xml forms,
 * StateFul) through {@link TestDataProvider#provide}, including their argument errors.
 */
class DataProvidersTest {

    @TempDir Path root;
    AcceptanceTestContext ctx;

    @BeforeEach
    void context() throws Exception {
        Files.createDirectories(root.resolve("tests"));
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setTestCasesBasePath(root.toString());
        cfg.setTestCaseDir("tests");
        ctx = new AcceptanceTestContext(cfg, getClass().getClassLoader());
    }

    private static GatfTestDataProvider prov(String names, String... args) {
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setProviderName("p");
        p.setProviderProperties(names);
        p.setArgs(args);
        return p;
    }

    // ---- Inline --------------------------------------------------------------------------------

    @Test
    void inlineRowsAreSplitOnCommas() {
        List<Map<String, String>> rows = new InlineValueTestDataProvider().provide(prov("a,b", "1,2", "3,4"), ctx);
        assertThat(rows).containsExactly(Map.of("a", "1", "b", "2"), Map.of("a", "3", "b", "4"));
    }

    @Test
    void inlineQuotedRowsKeepCommasAndUnderscoreSkipsAColumn() {
        List<Map<String, String>> rows = new InlineValueTestDataProvider()
                .provide(prov("a,_,c", "quoted=true", "\"x,1\", \"skip\" ,\"z\""), ctx);
        assertThat(rows).containsExactly(Map.of("a", "x,1", "c", "z"));
    }

    @Test
    void inlineNeedsValuesAndNames() {
        InlineValueTestDataProvider p = new InlineValueTestDataProvider();
        assertThatThrownBy(() -> p.provide(prov("a"), ctx)).hasMessageContaining("need variable values");
        assertThatThrownBy(() -> p.provide(prov(null, "1"), ctx)).hasMessageContaining("variableNames cannot be empty");
        assertThatThrownBy(() -> p.provide(prov(" , ", "1"), ctx)).hasMessageContaining("at-least a single variable name");
    }

    // ---- Random --------------------------------------------------------------------------------

    @Test
    void randomRowsFollowTheDeclaredTypes() {
        List<Map<String, String>> rows = new RandomValueTestDataProvider()
                .provide(prov("n,w,an,b,d", "number,alpha(4),alphanum,boolean,date(yyyy-MM-dd)", "3"), ctx);
        assertThat(rows).hasSize(3);
        for (Map<String, String> r : rows) {
            assertThat(r.get("n")).matches("-?\\d+");
            assertThat(r.get("w")).matches("[A-Za-z]{4}");
            assertThat(r.get("an")).matches("[A-Za-z0-9]{10}");
            assertThat(r.get("b")).isIn("true", "false");
            assertThat(r.get("d")).matches("\\d{4}-\\d{2}-\\d{2}");
        }
    }

    @Test
    void randomArgumentErrorsAreAssertions() {
        RandomValueTestDataProvider p = new RandomValueTestDataProvider();
        assertThatThrownBy(() -> p.provide(prov("a"), ctx)).hasMessageContaining("No arguments");
        assertThatThrownBy(() -> p.provide(prov("a", "number"), ctx)).hasMessageContaining("variableTypes and count");
        assertThatThrownBy(() -> p.provide(prov("a", "number", "x"), ctx)).hasMessageContaining("should be a number");
        assertThatThrownBy(() -> p.provide(prov("a", "number", " "), ctx)).hasMessageContaining("count not defined");
        assertThatThrownBy(() -> p.provide(prov("a", "colour", "1"), ctx)).hasMessageContaining("variable type needs to be one of");
        assertThatThrownBy(() -> p.provide(prov("a,b", "number", "1"), ctx)).hasMessageContaining("don't match");
        // DELTA-187 finding P3: types are split on ',', so the range form number(5,9) cannot be used here
        assertThatThrownBy(() -> p.provide(prov("a", "number(5,9)", "1"), ctx)).hasMessageContaining("variable type needs to be one of");
    }

    // ---- File: csv -----------------------------------------------------------------------------

    @Test
    void csvRowsWithAndWithoutAHeaderAndBlankLinesSkipped() throws Exception {
        Files.writeString(root.resolve("tests/p.csv"), "name,age\nann,10\n,\nbob,20\n");
        List<Map<String, String>> withHeader = new FileTestDataProvider().provide(prov("n,a", "p.csv", "csv", "header=true"), ctx);
        assertThat(withHeader).containsExactly(Map.of("n", "ann", "a", "10"), Map.of("n", "bob", "a", "20"));
        List<Map<String, String>> noHeader = new FileTestDataProvider().provide(prov("n,a", "p.csv", "csv"), ctx);
        assertThat(noHeader).hasSize(3).first().isEqualTo(Map.of("n", "name", "a", "age"));
    }

    @Test
    void csvCustomSeparatorAndBaseDirFallback() throws Exception {
        Files.writeString(root.resolve("semi.csv"), "a;b\nc;d\n");   // not under tests/: found in the base path
        List<Map<String, String>> rows = new FileTestDataProvider().provide(prov("x,y", "semi.csv", "csv", "separator=;"), ctx);
        assertThat(rows).containsExactly(Map.of("x", "a", "y", "b"), Map.of("x", "c", "y", "d"));
    }

    @Test
    void csvWithTooFewColumnsIsRejected() throws Exception {
        Files.writeString(root.resolve("tests/short.csv"), "a\n");
        assertThatThrownBy(() -> new FileTestDataProvider().provide(prov("x,y", "short.csv", "csv"), ctx))
                .hasMessageContaining("number of columns");
    }

    // ---- File: xls / xlsx ----------------------------------------------------------------------

    private void workbook(Workbook wb, Path to) throws Exception {
        Sheet s0 = wb.createSheet("first");
        Row h = s0.createRow(0);
        h.createCell(0).setCellValue("name");
        h.createCell(1).setCellValue("qty");
        Row r = s0.createRow(1);
        r.createCell(0).setCellValue("pen");
        r.createCell(1).setCellValue(3);
        Sheet s1 = wb.createSheet("second");
        s1.createRow(0).createCell(0).setCellValue("only");
        s1.getRow(0).createCell(1).setCellValue("here");
        try (FileOutputStream out = new FileOutputStream(to.toFile())) {
            wb.write(out);
        }
        wb.close();
    }

    @Test
    void xlsAndXlsxSheetsAreRead() throws Exception {
        workbook(new XSSFWorkbook(), root.resolve("tests/w.xlsx"));
        workbook(new HSSFWorkbook(), root.resolve("tests/w.xls"));
        for (String f : new String[] {"xlsx", "xls"}) {
            List<Map<String, String>> first = new FileTestDataProvider().provide(prov("n,q", "w." + f, f, "header=yes"), ctx);
            assertThat(first).as(f).containsExactly(Map.of("n", "pen", "q", "3"));
            List<Map<String, String>> second = new FileTestDataProvider().provide(prov("n,q", "w." + f, f, "sheet=1"), ctx);
            assertThat(second).as(f).containsExactly(Map.of("n", "only", "q", "here"));
            assertThatThrownBy(() -> new FileTestDataProvider().provide(prov("n,q", "w." + f, f, "sheet=7"), ctx))
                    .hasMessageContaining("Invalid sheet number");
        }
    }

    // ---- File: json / xml ----------------------------------------------------------------------

    @Test
    void jsonVariablesAreJsonPathsOfEqualLength() throws Exception {
        Files.writeString(root.resolve("tests/p.json"), "{\"p\":[{\"n\":\"cy\",\"a\":\"1\"},{\"n\":\"di\",\"a\":\"2\"}],\"one\":[\"x\"]}");
        List<Map<String, String>> rows = new FileTestDataProvider().provide(prov("$.p[*].n,$.p[*].a", "p.json", "json"), ctx);
        // DELTA-187 finding P2: the row keys are the JSONPaths themselves, which ${..} placeholders cannot name
        assertThat(rows).containsExactly(Map.of("$.p[*].n", "cy", "$.p[*].a", "1"), Map.of("$.p[*].n", "di", "$.p[*].a", "2"));
        assertThatThrownBy(() -> new FileTestDataProvider().provide(prov("$.p[*].n,$.one[*]", "p.json", "json"), ctx))
                .hasMessageContaining("Variable set sizes don't match");
    }

    @Test
    void xmlVariablesAreXPathsToTextOrAttributes() throws Exception {
        Files.writeString(root.resolve("tests/p.xml"),
                "<people><person id=\"1\"><name>eve</name></person><person id=\"2\"><name>fay</name></person></people>");
        List<Map<String, String>> rows = new FileTestDataProvider()
                .provide(prov("people.person.name.text(),people.person/@id", "p.xml", "xml"), ctx);
        assertThat(rows).hasSize(2);
        assertThat(rows.get(1)).containsEntry("people.person.name.text()", "fay").containsEntry("people.person/@id", "2");
        assertThatThrownBy(() -> new FileTestDataProvider().provide(prov("people.person", "p.xml", "xml"), ctx))
                .as("an element has no node value").hasMessageContaining("is null");
    }

    // ---- File: errors, hash, stateful ----------------------------------------------------------

    @Test
    void fileArgumentErrors() throws Exception {
        FileTestDataProvider p = new FileTestDataProvider();
        assertThatThrownBy(() -> p.provide(prov("a"), ctx)).hasMessageContaining("No arguments");
        assertThatThrownBy(() -> p.provide(prov("a", "x.csv"), ctx)).hasMessageContaining("2 arguments");
        assertThatThrownBy(() -> p.provide(prov("a", " ", "csv"), ctx)).hasMessageContaining("filePath cannot be empty");
        assertThatThrownBy(() -> p.provide(prov("a", "missing.csv", "csv"), ctx)).hasMessageContaining("Unable to find missing.csv");
        Files.writeString(root.resolve("tests/p.txt"), "a");
        assertThatThrownBy(() -> p.provide(prov("a", "p.txt", "yaml"), ctx)).hasMessageContaining("Invalid fileType yaml");
    }

    @Test
    void theHashChangesWithTheFileAndIsNullWhenMissing() throws Exception {
        Path f = root.resolve("tests/h.csv");
        Files.writeString(f, "a\n");
        FileTestDataProvider p = new FileTestDataProvider();
        String h1 = p.getHash(prov("a", "h.csv", "csv"), ctx);
        Files.writeString(f, "b\n");
        String h2 = p.getHash(prov("a", "h.csv", "csv"), ctx);
        assertThat(h1).hasSize(128).isNotEqualTo(h2);
        assertThat(p.getHash(prov("a", "gone.csv", "csv"), ctx)).isNull();
    }

    @Test
    void statefulIsAFileProvider() throws Exception {
        Files.writeString(root.resolve("tests/s.csv"), "1\n2\n");
        assertThat(new StateFulFileTestDataProvider().provide(prov("v", "s.csv", "csv"), ctx)).hasSize(2);
    }

    @Test
    void theStaticEntryPointTreatsVariableNamesAsTheFileType() throws Exception {
        // DELTA-187 finding P1: provide(path, vars, ctx) (seleasy `#file {path} {vars}`) passes vars as the file
        // type, so it only works when the variable list happens to be "csv"/"json"/"xml"/"xls"/"xlsx"
        Files.writeString(root.resolve("tests/v.csv"), "1\n");
        assertThatThrownBy(() -> FileTestDataProvider.provide("v.csv", "a", ctx)).hasMessageContaining("Invalid fileType a");
    }

    // ---- the provider bean ---------------------------------------------------------------------

    @Test
    void providerBeanCopiesAndDefaultsToEnabled() {
        GatfTestDataProvider p = prov("a", "x");
        p.setLive(true);
        p.setDataSourceName("ds");
        p.setQueryStr("q");
        p.setSourceProperties("s");
        p.setProviderClass("c");
        assertThat(p.enabledUnset()).isTrue();
        assertThat(p.isEnabled()).isTrue(); // Δ232: unset means enabled
        p.setEnabled(false);
        assertThat(new GatfTestDataProvider(p).isEnabled()).isFalse();
        p.setEnabled(true);
        GatfTestDataProvider c = new GatfTestDataProvider(p);
        assertThat(c.getProviderName()).isEqualTo("p");
        assertThat(c.isLive()).isTrue();
        assertThat(c.isEnabled()).isTrue();
        assertThat(c.getArgs()).containsExactly("x").isNotSameAs(p.getArgs());
        assertThat(c.getDataSourceName()).isEqualTo("ds");
        assertThat(c.getQueryStr()).isEqualTo("q");
        assertThat(c.getSourceProperties()).isEqualTo("s");
        assertThat(c.getProviderClass()).isEqualTo("c");
    }
}
