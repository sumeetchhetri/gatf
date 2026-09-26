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
package com.gatf.generator.core;

import java.io.File;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import com.gatf.docs.JiraClient;
import com.gatf.docs.Sheets;
import com.gatf.docs.TestDoc;
import com.gatf.docs.TestDocsGenerator;
import com.gatf.docs.Traceability;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Q11 — {@code gatf docs [config…] [-o dir] [--format xlsx|csv|both] [--requirements file] [--results file]
 * [--req-pattern regex] [--requirements-jql JQL]}: test-case documents, traceability matrix and coverage from the configured tests.
 *
 * <p>Δ190: {@code --ids}, {@code --data-rows}, {@code --export} (+ {@code --tm-ids}, {@code --azure-area-path}),
 * {@code --no-views}, {@code --strict}, and the reverse {@code --to-sel <cases.xlsx|csv> [--ai]}.
 */
public final class DocsCli {

    static final String USAGE = "gatf docs [config...] [-o <dir>] [--format xlsx|csv|both] [--requirements <file.csv|xlsx>] "
            + "[--results <gatf-results.json>] [--req-pattern <regex>] [--requirements-jql <JQL>] [--ids stable|sequential] "
            + "[--data-rows table|expand] [--export testrail,xray-csv,xray-json,zephyr,azure|all] [--tm-ids <file.csv>] "
            + "[--azure-area-path <path>] [--no-views] [--strict] | gatf docs --to-sel <cases.xlsx|csv> [-o <dir>] [--ai] [config]";

    private DocsCli() {}

    static int run(String[] args, File cwd, PrintStream out, PrintStream err) {
        List<String> configs = new ArrayList<String>();
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        String outDir = null, jql = null, toSel = null, tmIds = null;
        boolean strict = false, ai = false;
        try {
            for (int i = 0; i < args.length; i++) {
                String a = args[i];
                switch (a) {
                    case "-o": case "--out": outDir = value(args, ++i, a); break;
                    case "--format":
                        o.format = value(args, ++i, a).toLowerCase();
                        if (!o.format.matches("xlsx|csv|both")) throw new IllegalArgumentException("--format must be xlsx, csv or both");
                        break;
                    case "--requirements": o.requirementsFile = resolve(cwd, value(args, ++i, a)).toPath(); break;
                    case "--requirements-jql": jql = value(args, ++i, a); break;
                    case "--results": o.resultsFile = resolve(cwd, value(args, ++i, a)).toPath(); break;
                    case "--ids":
                        o.ids = value(args, ++i, a).toLowerCase(java.util.Locale.ROOT);
                        if (!o.ids.matches("stable|sequential")) throw new IllegalArgumentException("--ids must be stable or sequential");
                        break;
                    case "--data-rows":
                        o.dataRows = value(args, ++i, a).toLowerCase(java.util.Locale.ROOT);
                        if (!o.dataRows.matches("table|expand")) throw new IllegalArgumentException("--data-rows must be table or expand");
                        break;
                    case "--export": o.exports = com.gatf.docs.ToolExports.parse(value(args, ++i, a)); break;
                    case "--tm-ids": tmIds = value(args, ++i, a); break;
                    case "--azure-area-path": o.exportOptions.azureAreaPath = value(args, ++i, a).trim(); break;
                    case "--no-views": o.views = false; break;
                    case "--strict": strict = true; break;
                    case "--to-sel": toSel = value(args, ++i, a); break;
                    case "--ai": ai = true; break;
                    case "--req-pattern":
                        try {
                            o.reqPattern = Pattern.compile(value(args, ++i, a));
                        } catch (java.util.regex.PatternSyntaxException e) {
                            throw new IllegalArgumentException("invalid --req-pattern: " + e.getDescription());
                        }
                        break;
                    default:
                        if (a.startsWith("-")) throw new IllegalArgumentException("unknown option " + a);
                        configs.add(a);
                }
            }
            if (ai && toSel == null) throw new IllegalArgumentException("--ai fills a --to-sel skeleton; give --to-sel <cases.xlsx|csv>");
            if (toSel != null) return toSel(resolve(cwd, toSel).toPath(), resolve(cwd, outDir != null ? outDir : "gatf-skeletons").toPath(), ai,
                    configs.isEmpty() ? null : resolve(cwd, configs.get(0)), out);
            if (configs.isEmpty()) {
                for (String d : new String[] { "gatf-config.json", "gatf-config.xml" }) {
                    if (new File(cwd, d).isFile()) { configs.add(d); break; }
                }
                if (configs.isEmpty()) throw new IllegalArgumentException("no config given and no gatf-config.json / gatf-config.xml here");
            }
            if (o.requirementsFile != null && !o.requirementsFile.toFile().isFile()) throw new IllegalArgumentException("requirements file not found: " + o.requirementsFile);
            if (o.resultsFile != null && !o.resultsFile.toFile().isFile()) throw new IllegalArgumentException("results file not found: " + o.resultsFile);
            o.outDir = resolve(cwd, outDir != null ? outDir : "gatf-docs").toPath();
            if (tmIds != null) {
                java.nio.file.Path m = resolve(cwd, tmIds).toPath();
                if (!m.toFile().isFile()) throw new IllegalArgumentException("--tm-ids file not found: " + tmIds);
                o.exportOptions.toolIds = com.gatf.docs.ToolExports.readIdMap(m);
            }
            if (jql != null) importJira(jql, o, out);
            int rc = generate(configs, cwd, o, out, err);
            return rc == 0 && strict && lastUnknown > 0 ? 2 : rc;
        } catch (IllegalArgumentException e) {
            err.println("gatf docs: " + e.getMessage());
            err.println("usage: " + USAGE);
            return 1;
        } catch (Exception e) {
            err.println("gatf docs: " + (e.getMessage() == null ? e.toString() : e.getMessage()));
            return 1;
        }
    }

    /** {@code --requirements-jql}: Jira issues (plus any --requirements file rows, which win) → a temp requirements csv. */
    private static void importJira(String jql, TestDocsGenerator.Options o, PrintStream out) throws Exception {
        List<Traceability.Req> reqs = o.requirementsFile != null ? Sheets.readRequirements(o.requirementsFile) : new ArrayList<Traceability.Req>();
        Set<String> ids = new HashSet<String>();
        for (Traceability.Req r : reqs) ids.add(r.id);
        List<Traceability.Req> jira = JiraClient.requirements(jql, System.getenv());
        for (Traceability.Req r : jira) if (ids.add(r.id)) reqs.add(r);
        List<String[]> rows = new ArrayList<String[]>();
        for (Traceability.Req r : reqs) rows.add(new String[] { r.id, r.title, r.module });
        Path tmp = Files.createTempFile("gatf-requirements-", ".csv");
        tmp.toFile().deleteOnExit();
        Sheets.writeCsv(tmp, new String[] { "id", "title", "module" }, rows);
        o.requirementsFile = tmp;
        out.println("Imported " + jira.size() + " requirement(s) from Jira");
    }

    /** Δ190: unknown statements + structure problems of the last {@link #generate} (for --strict). */
    static int lastUnknown;

    /** Also used by {@code gatf test --reporter …,docs} after the run. */
    static int generate(List<String> configs, File cwd, TestDocsGenerator.Options o, PrintStream out) throws Exception {
        return generate(configs, cwd, o, out, out);
    }

    static int generate(List<String> configs, File cwd, TestDocsGenerator.Options o, PrintStream out, PrintStream err) throws Exception {
        List<TestDoc> docs = new ArrayList<TestDoc>();
        int[] skipped = { 0 };
        com.gatf.docs.SelDocs.Report report = new com.gatf.docs.SelDocs.Report();
        for (String c : configs) {
            File f = resolve(cwd, c);
            if (!f.isFile()) throw new IllegalArgumentException("config not found: " + c);
            GatfExecutorConfig cfg = load(f);
            if (o.resultsFile == null) {
                Path r = defaultResults(cfg, f.getAbsoluteFile().getParentFile());
                if (r != null) o.resultsFile = r;
            }
            docs.addAll(TestDocsGenerator.collect(cfg, f.getAbsoluteFile().getParentFile(), o, o.outDir, skipped, report));
        }
        if (docs.isEmpty()) throw new IllegalArgumentException("no test cases or scripts found for " + String.join(", ", configs));
        TestDocsGenerator.Outcome r = TestDocsGenerator.write(docs, o);
        out.println("Documented " + r.testCases + " test case(s); " + r.requirements + " requirement(s), " + r.covered + " covered"
                + (r.statusApplied ? "; status from " + o.resultsFile : "; no run results (status 'not run')")
                + (skipped[0] > 0 ? "; " + skipped[0] + " file(s) skipped (missing, unreadable or not test cases)" : ""));
        for (String w : r.written) out.println("  " + w);
        // Δ190: what could not be put in words (the corpus parity test keeps the built-in statements at zero)
        lastUnknown = report.unknown.size() + report.problems.size();
        if (!report.unknown.isEmpty()) {
            err.println(report.unknown.size() + " statement(s) documented as written (no plain-words template):");
            for (int i = 0; i < Math.min(20, report.unknown.size()); i++) err.println("  " + report.unknown.get(i));
        }
        if (!report.problems.isEmpty()) {
            err.println(report.problems.size() + " structure problem(s) the transpiler rejects:");
            for (int i = 0; i < Math.min(20, report.problems.size()); i++) err.println("  " + report.problems.get(i));
        }
        return 0;
    }

    /** Δ190: {@code --to-sel}: manual cases (xlsx/csv) → seleasy skeletons; {@code --ai} fills steps through the config's AI provider. */
    static int toSel(java.nio.file.Path cases, java.nio.file.Path outDir, boolean ai, File config, PrintStream out) throws Exception {
        if (!cases.toFile().isFile()) throw new IllegalArgumentException("--to-sel file not found: " + cases);
        String n = cases.getFileName().toString().toLowerCase(java.util.Locale.ROOT);
        if (!n.endsWith(".xlsx") && !n.endsWith(".csv")) throw new IllegalArgumentException("--to-sel needs a .xlsx or .csv file");
        List<String[]> rows = n.endsWith(".xlsx") ? Sheets.readXlsx(cases) : Sheets.readCsv(cases);
        java.util.function.Function<String, String> fill = null;
        if (ai) {
            File cfg = config != null ? config : new File(cases.toAbsolutePath().getParent().toFile(), "gatf-config.xml");
            com.gatf.ai.AiClient client = PlanCli.openAi(cfg);
            if (client == null || !client.configured()) {
                out.println("AI is not configured" + (client == null ? "" : " (" + client.status() + ")") + ": writing TODO skeletons only");
            } else {
                fill = prompt -> {
                    try {
                        return client.ask(new com.gatf.ai.AiPrompt(com.gatf.docs.SelSkeleton.systemPrompt(), prompt)).text;
                    } catch (com.gatf.ai.AiException e) {
                        throw new IllegalStateException(e.getMessage());
                    }
                };
            }
        }
        com.gatf.docs.SelSkeleton.Result r = com.gatf.docs.SelSkeleton.write(com.gatf.docs.SelSkeleton.read(rows), cases.getFileName().toString(), fill);
        for (String name : r.files.keySet()) {   // all paths checked before anything is written
            if (!outDir.resolve(name).normalize().startsWith(outDir.normalize())) throw new IllegalArgumentException("module name leaves the output folder: " + name);
        }
        Files.createDirectories(outDir);
        for (java.util.Map.Entry<String, String> e : r.files.entrySet()) {
            Path f = outDir.resolve(e.getKey()).normalize();
            Files.createDirectories(f.getParent());
            Files.write(f, e.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            out.println("  " + f);
        }
        out.println("Wrote " + r.files.size() + " skeleton script(s) for " + r.cases + " test case(s)"
                + (fill != null ? "; AI filled " + r.aiFilled + " step(s), " + r.aiRejected + " suggestion(s) rejected by the gate" : "")
                + (r.skippedValues > 0 ? "; " + r.skippedValues + " text(s) kept as comments only (not safe in a step value)" : ""));
        for (String note : r.notes) out.println("  " + note);
        return 0;
    }

    static GatfExecutorConfig load(File f) throws Exception {
        String n = f.getName().toLowerCase();
        if (n.endsWith(".xml")) return WorkflowContextHandler.XOM.readValue(f, GatfExecutorConfig.class);
        if (n.endsWith(".json")) return WorkflowContextHandler.OM.readValue(f, GatfExecutorConfig.class);
        throw new IllegalArgumentException("config must be .xml or .json: " + f);
    }

    /** The run's {@code gatf-results.json}: {@code <outFilesBasePath | config dir | cwd>/<outFilesDir | out>/}, when it exists. Also used by the console's /misc?action=testdocs. */
    public static Path defaultResults(GatfExecutorConfig cfg, File cfgDir) {
        String sub = cfg.getOutFilesDir() != null ? cfg.getOutFilesDir() : "out";
        List<File> bases = new ArrayList<File>();
        if (cfg.getOutFilesBasePath() != null) bases.add(new File(cfg.getOutFilesBasePath()));
        bases.add(cfgDir);
        bases.add(new File("."));
        for (File b : bases) {
            File r = new File(new File(b, sub), "gatf-results.json");
            if (r.isFile()) return r.toPath();
        }
        return null;
    }

    private static String value(String[] args, int i, String opt) {
        if (i >= args.length) throw new IllegalArgumentException(opt + " needs a value");
        return args[i];
    }

    private static File resolve(File cwd, String p) {
        File f = new File(p);
        return f.isAbsolute() ? f : new File(cwd, p);
    }
}
