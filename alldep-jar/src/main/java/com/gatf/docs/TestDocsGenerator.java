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
package com.gatf.docs;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.SetupScripts;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.finder.CSVFamilyTestCaseFinder.CSVTestCaseFinder;
import com.gatf.executor.finder.CSVFamilyTestCaseFinder.XLSTestCaseFinder;
import com.gatf.executor.finder.CSVFamilyTestCaseFinder.XLSXTestCaseFinder;
import com.gatf.executor.finder.JSONTestCaseFinder;
import com.gatf.executor.finder.TestCaseFinder;
import com.gatf.executor.finder.XMLTestCaseFinder;

/**
 * Q11 — test scripts → test-case documents, traceability matrix and coverage (xlsx and/or csv).
 *
 * <p>API configs: every test case the executor would find (same finders, same {@code ignoreFiles}). UI configs:
 * every configured seleasy script ({@link SelDocs}). Requirements: @tags matching the requirement pattern, optionally
 * joined with a requirements file. Status: the last run's {@code gatf-results.json}, when given.
 *
 * <p>Δ190: stable IDs ({@link StableIds}), data-provider rows (a data table or one case per row), the reverse matrix
 * (tests with no requirement), the run matrix (test × browser, and Δ175 profile / data row via
 * {@link DataRows.MatrixRows}), test-management exports ({@link ToolExports}), and the same matrices as a standalone
 * page ({@code gatf-traceability.html}) and JSON ({@code gatf-traceability.json}, read by the console's view).
 */
public final class TestDocsGenerator {

    public static final class Options {
        public Path outDir;
        public String format = "both";              // xlsx | csv | both
        public Path requirementsFile;
        public Path resultsFile;
        public Pattern reqPattern = TestDoc.DEFAULT_REQ;
        /** Δ190: stable (derived from source + name) or sequential (TC-0001… in document order, as before). */
        public String ids = "stable";
        /** Δ190: table (one parameterised case with its data rows) or expand (one case per known row). */
        public String dataRows = "table";
        /** Δ190: test-management exports ({@link ToolExports#TOOLS}). */
        public List<String> exports = new ArrayList<String>();
        public ToolExports.Options exportOptions = new ToolExports.Options();
        /** Δ190: also write gatf-traceability.html / .json (the report and console views). */
        public boolean views = true;
        /** Δ190a hook: Δ175 data-matrix rows (NONE: with {@code dataRows = expand}, read from the results file's matrix records). */
        public DataRows.MatrixRows matrix = DataRows.MatrixRows.NONE;
    }

    public static final class Outcome {
        public final List<String> written = new ArrayList<String>();
        public int testCases, requirements, covered, unlinked;
        public boolean statusApplied;
        /** Δ190: statements the generator could not put in words, and structure the transpiler rejects. */
        public final List<String> unknown = new ArrayList<String>(), problems = new ArrayList<String>();
    }

    private TestDocsGenerator() {}

    /** Test-case docs for one executor config; {@code baseDir} is used when the config has no testCasesBasePath. */
    public static List<TestDoc> collect(GatfExecutorConfig cfg, File baseDir, Pattern reqPattern, Path skipUnder, int[] skipped) {
        Options o = new Options();
        o.reqPattern = reqPattern;
        return collect(cfg, baseDir, o, skipUnder, skipped, new SelDocs.Report());
    }

    /** Δ190: with the generation options; unknown statements and structure problems go to {@code report}. */
    public static List<TestDoc> collect(GatfExecutorConfig cfg, File baseDir, Options opts, Path skipUnder, int[] skipped, SelDocs.Report report) {
        Pattern reqPattern = opts.reqPattern;
        File base = cfg.getTestCasesBasePath() != null ? new File(cfg.getTestCasesBasePath()) : baseDir;
        File testDir = cfg.getTestCaseDir() != null ? new File(base, cfg.getTestCaseDir()) : base;
        List<TestDoc> docs = new ArrayList<TestDoc>();
        if (cfg.isSeleniumExecutor()) {
            String[] scripts = cfg.getSeleniumScripts();
            if (cfg.getSeleniumScript() != null && !cfg.getSeleniumScript().trim().isEmpty()) {
                // E4: the folder / list-file form, expanded as the executor does (it replaces seleniumScripts there too)
                try {
                    List<String> l = SetupScripts.expandSeleniumScript(cfg.getSeleniumScript(), testDir);
                    scripts = l.toArray(new String[l.size()]);
                } catch (java.io.IOException e) {
                    // as in the executor: an unreadable seleniumScript leaves seleniumScripts
                }
            }
            if (scripts == null) return docs;
            // E4: loginOnce / globalSetup / globalTeardown are run around the suite, not test cases
            scripts = SetupScripts.excludeResolved(scripts, n -> {
                File f = firstFile(new File(testDir, n), new File(base, n), new File(n));
                return f != null ? f : new File(testDir, n);
            }, cfg.getLoginOnce(), cfg.getGlobalSetup(), cfg.getGlobalTeardown());
            SelDocs.Options so = new SelDocs.Options();
            so.reqPattern = reqPattern;
            so.dataRows = opts.dataRows;
            so.plugins = plugins(testDir, base, baseDir);
            so.data = DataRows.config(providers(cfg), testDir);
            for (String s : scripts) {
                File f = firstFile(new File(s), new File(testDir, s), new File(base, s));
                if (f == null) {
                    skipped[0]++;
                    continue;
                }
                String rel = s;
                if (new File(s).isAbsolute() && f.toPath().toAbsolutePath().normalize().startsWith(testDir.toPath().toAbsolutePath().normalize())) {
                    rel = testDir.toPath().toAbsolutePath().normalize().relativize(f.toPath().toAbsolutePath().normalize()).toString().replace('\\', '/');   // folder form
                }
                try {
                    docs.addAll(SelDocs.fromScript(f.toPath(), rel, module(rel), so, report));
                } catch (Exception e) {
                    skipped[0]++;
                }
            }
            return docs;
        }
        TestCaseFinder[] finders = { new XMLTestCaseFinder(), new JSONTestCaseFinder(), new CSVTestCaseFinder(), new XLSTestCaseFinder(),
                new XLSXTestCaseFinder() };
        String[] exts = { ".xml", ".json", ".csv", ".xls", ".xlsx" };
        for (int i = 0; i < finders.length; i++) {
            final String ext = exts[i];
            List<File> files = new ArrayList<File>();
            TestCaseFinder.getFiles(testDir, (dir, name) -> !new File(dir, name).isDirectory() && name.toLowerCase(Locale.ROOT).endsWith(ext), files);
            files = TestCaseFinder.filterFiles(cfg.getIgnoreFiles(), files, testDir);
            files = TestCaseFinder.orderFiles(cfg.getOrderedFiles(), true, files, testDir);   // stable, human order
            for (File file : files) {
                if (skipUnder != null && file.toPath().toAbsolutePath().normalize().startsWith(skipUnder.toAbsolutePath().normalize())) continue;
                String rel = TestCaseFinder.getRelativePath(file, testDir);
                List<TestCase> tcs;
                try {
                    tcs = finders[i].resolveTestCases(file);
                } catch (Exception e) {
                    skipped[0]++;       // not a test-case file (e.g. a config)
                    continue;
                }
                if (tcs == null) continue;
                for (TestCase tc : tcs) {
                    tc.setSourcefileName(rel);
                    docs.add(ApiDocs.from(tc, module(rel), reqPattern));
                }
            }
        }
        return docs;
    }

    /** Δ190: the project's plugin statement names (plugins.txt and plugins/ jars, as the transpiler finds them). */
    static java.util.Set<String> plugins(File... bases) {
        java.util.Set<String> out = new java.util.HashSet<String>();
        try {
            for (java.util.Map<String, Object> p : com.gatf.selenium.PluginCatalog.list(java.util.Arrays.asList(bases))) {
                Object n = p.get("name");
                if (n != null) out.add(n.toString().toLowerCase(Locale.ROOT));
            }
        } catch (RuntimeException | LinkageError e) {
            // a broken plugin jar: its statements are reported as unknown, the run reports the jar
        }
        return out;
    }

    /** Δ190: config providers as {@code name → [class, properties, args…]} for {@link DataRows#config}. */
    static java.util.Map<String, String[]> providers(GatfExecutorConfig cfg) {
        java.util.Map<String, String[]> m = new java.util.LinkedHashMap<String, String[]>();
        if (cfg.getGatfTestDataConfig() == null || cfg.getGatfTestDataConfig().getProviderTestDataList() == null) return m;
        for (com.gatf.executor.dataprovider.GatfTestDataProvider p : cfg.getGatfTestDataConfig().getProviderTestDataList()) {
            if (p == null || p.getProviderName() == null) continue;
            String[] args = p.getArgs() == null ? new String[0] : p.getArgs();
            String[] v = new String[args.length + 2];
            v[0] = p.getProviderClass();
            v[1] = p.getProviderProperties();
            System.arraycopy(args, 0, v, 2, args.length);
            m.put(p.getProviderName(), v);
        }
        return m;
    }

    private static File firstFile(File... candidates) {
        for (File f : candidates) if (f.isFile()) return f;
        return null;
    }

    static String module(String relPath) {
        String p = relPath == null ? "" : relPath.replace('\\', '/');
        int i = p.lastIndexOf('/');
        return i < 0 ? "" : p.substring(0, i);
    }

    /** Result records from gatf-results.json. */
    public static List<Traceability.Result> readResults(Path json) throws Exception {
        List<Traceability.Result> out = new ArrayList<Traceability.Result>();
        JsonNode root = new ObjectMapper().readTree(json.toFile());
        for (JsonNode t : root.path("tests")) {
            out.add(new Traceability.Result(t.path("suite").asText(""), t.path("name").asText(""), t.path("status").asText(""),
                    t.path("error").isNull() ? "" : t.path("error").asText(""), variant(t)));
        }
        return out;
    }

    /** Δ190: a record's run variant: {@code variant}, else {@code profile} / browser / Δ218 {@code axes} ({@code name=value}) / {@code row} (Δ175, Δ190a). */
    static String variant(JsonNode t) {
        if (t.hasNonNull("variant")) return t.path("variant").asText("");
        List<String> parts = new ArrayList<String>();
        if (t.hasNonNull("profile")) parts.add(t.path("profile").asText(""));
        if (t.hasNonNull("browser")) parts.add(t.path("browser").asText(""));
        else {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("^\\[([^\\]]*)\\]").matcher(t.path("name").asText(""));
            if (m.find() && (t.hasNonNull("profile") || t.hasNonNull("row"))) parts.add(m.group(1));
        }
        // Δ218: named matrix axes, in the order and form of MatrixRow.label
        for (java.util.Iterator<java.util.Map.Entry<String, JsonNode>> it = t.path("axes").fields(); it.hasNext();) {
            java.util.Map.Entry<String, JsonNode> e = it.next();
            parts.add(e.getKey() + "=" + e.getValue().asText(""));
        }
        if (t.hasNonNull("row")) parts.add("row " + t.path("row").asText(""));
        parts.removeIf(String::isEmpty);
        return parts.isEmpty() ? null : String.join("/", parts);
    }

    /** Δ190: Δ175 matrix rows: a case with variants becomes one case per variant. */
    static List<TestDoc> expandMatrix(List<TestDoc> docs, DataRows.MatrixRows matrix) {
        if (matrix == null || matrix == DataRows.MatrixRows.NONE) return docs;
        List<TestDoc> out = new ArrayList<TestDoc>();
        for (TestDoc d : docs) {
            List<String> vs = matrix.variants(d);
            if (vs == null || vs.isEmpty()) {
                out.add(d);
                continue;
            }
            for (String v : vs) {
                TestDoc c = d.copy();
                c.variant = v;
                c.title = d.title + " [" + v + "]";
                out.add(c);
            }
        }
        return out;
    }

    /** Δ190: IDs (stable by default), status, requirements: everything the sheets and views share. */
    public static final class Model {
        public final List<TestDoc> docs;
        public final List<Traceability.Req> reqs;
        public final List<String[]> matrix, coverage, unlinked, runMatrix;
        public final boolean statusApplied;

        Model(List<TestDoc> docs, List<Traceability.Req> reqs, boolean statusApplied) {
            this.docs = docs;
            this.reqs = reqs;
            this.statusApplied = statusApplied;
            this.matrix = Traceability.matrix(reqs, docs);
            this.coverage = Traceability.coverage(reqs, docs, matrix, statusApplied);
            this.unlinked = Traceability.unlinked(docs);
            this.runMatrix = Traceability.runMatrix(docs);
        }
    }

    public static Model model(List<TestDoc> in, Options o) throws Exception {
        DataRows.MatrixRows mx = o.matrix;
        // Δ175: --data-rows expand + a matrix run's results: one case per matrix row (MatrixRunRows)
        if ((mx == null || mx == DataRows.MatrixRows.NONE) && "expand".equals(o.dataRows) && o.resultsFile != null && Files.isRegularFile(o.resultsFile)) {
            mx = MatrixRunRows.fromResults(o.resultsFile);
        }
        List<TestDoc> docs = expandMatrix(in, mx);
        if ("sequential".equals(o.ids)) Traceability.number(docs);
        else StableIds.assign(docs);
        boolean applied = false;
        if (o.resultsFile != null && Files.isRegularFile(o.resultsFile)) {
            Traceability.applyResults(docs, readResults(o.resultsFile));
            applied = true;
        }
        List<Traceability.Req> fromFile = o.requirementsFile != null ? Sheets.readRequirements(o.requirementsFile) : new ArrayList<Traceability.Req>();
        return new Model(docs, Traceability.requirements(fromFile, docs), applied);
    }

    /** Assigns IDs, joins status and requirements, writes the files. */
    public static Outcome write(List<TestDoc> in, Options o) throws Exception {
        Outcome out = new Outcome();
        Model md = model(in, o);
        List<TestDoc> docs = md.docs;
        out.statusApplied = md.statusApplied;
        List<String[]> matrix = md.matrix;
        List<String[]> coverage = md.coverage;

        List<String[]> tcRows = new ArrayList<String[]>();
        for (TestDoc d : docs) tcRows.add(d.row());
        String[] covHeader = coverage.get(0);
        List<String[]> covRows = coverage.subList(1, coverage.size());
        boolean runs = md.runMatrix.get(0).length > 2;

        Files.createDirectories(o.outDir);
        String fmt = o.format == null ? "both" : o.format.toLowerCase(Locale.ROOT);
        if (fmt.equals("xlsx") || fmt.equals("both")) {
            List<Sheets.Sheet> sheets = new ArrayList<Sheets.Sheet>();
            sheets.add(new Sheets.Sheet("Test Cases", TestDoc.COLUMNS, tcRows, new int[] { 14, 16, 26, 36, 7, 9, 18, 18, 36, 34, 60, 50, 12, 40, 30 }));
            sheets.add(new Sheets.Sheet("Traceability", Traceability.MATRIX_COLUMNS, matrix, new int[] { 16, 40, 16, 30, 7, 8, 8, 9, 16, 24, 10 }));
            sheets.add(new Sheets.Sheet("Unlinked Tests", Traceability.UNLINKED_COLUMNS, md.unlinked, new int[] { 14, 40, 7, 16, 26, 12 }));
            sheets.add(new Sheets.Sheet("Coverage", covHeader, covRows, new int[] { 36, 18, 10, 10, 10, 14 }));
            if (runs) sheets.add(new Sheets.Sheet("Run Matrix", md.runMatrix.get(0), md.runMatrix.subList(1, md.runMatrix.size()), new int[] { 14, 40, 12 }));
            Path x = o.outDir.resolve("gatf-testcases.xlsx");
            Sheets.writeXlsx(x, sheets);
            out.written.add(x.toString());
        }
        if (fmt.equals("csv") || fmt.equals("both")) {
            Path a = o.outDir.resolve("gatf-testcases.csv"), b = o.outDir.resolve("gatf-traceability.csv"), c = o.outDir.resolve("gatf-coverage.csv"),
                    u = o.outDir.resolve("gatf-unlinked.csv");
            Sheets.writeCsv(a, TestDoc.COLUMNS, tcRows);
            Sheets.writeCsv(b, Traceability.MATRIX_COLUMNS, matrix);
            Sheets.writeCsv(c, covHeader, covRows);
            Sheets.writeCsv(u, Traceability.UNLINKED_COLUMNS, md.unlinked);
            out.written.add(a.toString());
            out.written.add(b.toString());
            out.written.add(c.toString());
            out.written.add(u.toString());
            if (runs) {
                Path r = o.outDir.resolve("gatf-run-matrix.csv");
                Sheets.writeCsv(r, md.runMatrix.get(0), md.runMatrix.subList(1, md.runMatrix.size()));
                out.written.add(r.toString());
            }
        }
        for (String t : o.exports) out.written.add(ToolExports.write(t, docs, o.outDir, o.exportOptions).toString());
        if (o.views) {
            Path j = o.outDir.resolve("gatf-traceability.json"), h = o.outDir.resolve("gatf-traceability.html");
            com.fasterxml.jackson.databind.node.ObjectNode json = TraceView.json(md);
            Files.write(j, new ObjectMapper().writerWithDefaultPrettyPrinter().writeValueAsBytes(json));
            Files.write(h, TraceView.html(md).getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.written.add(j.toString());
            out.written.add(h.toString());
        }
        out.testCases = docs.size();
        out.requirements = md.reqs.size();
        out.unlinked = md.unlinked.size();
        for (String[] m : matrix) if (!m[8].equals("Not covered")) out.covered++;
        return out;
    }
}
