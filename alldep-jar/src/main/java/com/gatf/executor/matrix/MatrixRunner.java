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
package com.gatf.executor.matrix;

import java.io.File;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.ShardSplitter;
import com.gatf.executor.env.EnvProfiles;
import com.gatf.log.ReportMerger;
import com.gatf.secret.Redactor;

/**
 * Δ175: {@code gatf test --matrix <spec>}: runs the suite once per matrix row (profile × browser × data row, see
 * {@link MatrixSpec}), each row in its own {@code gatf test} JVM, then merges the rows into one report.
 * <ul>
 * <li>Every row runs, whatever the others do: a failing or crashing row is recorded and the next row starts.</li>
 * <li>Row output: {@code <out>/matrix/row-<id>/} (the child's whole out dir: reports, traces, screenshots), so trace and
 *     report paths carry the row id and stay valid file names on Windows and macOS ({@link SafeNames}).</li>
 * <li>Merged output in {@code <out>/}: {@code gatf-results.json} (every record tagged {@code matrixRow} + its axes, summary
 *     {@code matrix}), {@code gatf-junit.xml} (one suite per row and file), {@code index.data.json} (the console's merged
 *     view: one line per row).</li>
 * <li>{@code --shard i/n} deals whole rows to shards by their stable id ({@link MatrixSpec#shard}); {@code gatf
 *     merge-reports} joins the shards' {@code <out>} dirs.</li>
 * </ul>
 * Exit code: 0 when every row passed; 3 when they passed but a row breached an SLO; 1 otherwise.
 */
public final class MatrixRunner {

    /** What runs a row's child; the default starts {@code java ... GatfCli test ...}. Tests pass a fake. */
    public interface Launcher {
        /** Runs one row and returns its exit code; {@code rowFile} is the row's JSON ({@link MatrixRowOverlay#PROPERTY}). */
        int run(List<String> testArgs, File rowFile, File cwd) throws Exception;
    }

    /** The result of a matrix run. */
    public static final class Outcome {
        public int exitCode;
        /** The merged report dir ({@code <out>}), null when nothing ran. */
        public File mergedDir;
        public final List<MatrixRow> rows = new ArrayList<MatrixRow>();
        public final Map<String, Integer> exitCodes = new LinkedHashMap<String, Integer>();
        public ReportMerger.Summary summary;
    }

    private static final ObjectMapper OM = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    private static final XmlMapper XOM = (XmlMapper) new XmlMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private MatrixRunner() {}

    /** CLI entry ({@code args} = everything after {@code test}); never throws. */
    public static Outcome run(String config, String matrix, String shard, String env, String[] args, File cwd, PrintStream out, PrintStream err) {
        Outcome o = new Outcome();
        try {
            File cfgFile = new File(config);
            if (!cfgFile.isAbsolute()) cfgFile = new File(cwd, config);
            if (!cfgFile.isFile()) throw new IllegalArgumentException("config not found: " + config);
            GatfExecutorConfig cfg = load(cfgFile);
            return run(cfg, matrix, shard, env, args, cwd, out, err, null);
        } catch (IllegalArgumentException e) {
            err.println("gatf test --matrix: " + Redactor.mask(e.getMessage()));
            o.exitCode = 1;
            return o;
        } catch (Exception e) {
            err.println("gatf test --matrix: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + Redactor.mask(e.getMessage())));
            o.exitCode = 1;
            return o;
        }
    }

    /**
     * The run with a loaded config and a launcher (the testable core; null = the real child JVM, stopped after the spec's
     * {@code rowTimeoutMinutes}). Throws IllegalArgumentException before any row runs.
     */
    public static Outcome run(GatfExecutorConfig cfg, String matrix, String shard, String env, String[] args, File cwd, PrintStream out, PrintStream err,
            Launcher launcher) throws IOException {
        File base = cfg.getTestCasesBasePath() != null ? new File(cfg.getTestCasesBasePath()) : cwd;
        if (!base.isAbsolute()) base = new File(cwd, base.getPath());
        File testDir = new File(base, cfg.getTestCaseDir() != null ? cfg.getTestCaseDir() : "data");
        MatrixSpec spec = MatrixSpec.parse(matrix, cwd, testDir, providers(cfg, testDir));
        validate(spec, cfg, env);
        List<MatrixRow> all = spec.expand();
        ShardSplitter sh = ShardSplitter.parse(shard);
        List<MatrixRow> rows = MatrixSpec.shard(all, sh);
        if (launcher == null) {
            final long timeoutMs = spec.rowTimeoutMinutes * 60_000L;
            launcher = (a, f, c) -> launch(a, f, c, timeoutMs);
        }

        File outBase = new File(cfg.getOutFilesBasePath() != null ? cfg.getOutFilesBasePath() : cwd.getAbsolutePath());
        if (!outBase.isAbsolute()) outBase = new File(cwd, outBase.getPath());
        File outDir = new File(outBase, cfg.getOutFilesDir() != null && !cfg.getOutFilesDir().trim().isEmpty() ? cfg.getOutFilesDir().trim() : "out");
        File matrixDir = new File(outDir, "matrix");

        Outcome o = new Outcome();
        o.rows.addAll(rows);
        out.println();
        out.println("Matrix run: " + all.size() + " row(s), " + spec.mode + sizeNote(spec)
                + (spec.profiles.isEmpty() ? "" : ", profiles " + String.join(",", spec.profiles))
                + (spec.browsers.isEmpty() ? "" : ", browsers " + String.join(",", spec.browsers))
                + axesNote(spec)
                + (spec.data.isEmpty() ? "" : ", " + spec.data.size() + " data row(s) from " + spec.dataSource)
                + (sh == null ? "" : "; " + sh.describe() + " runs " + rows.size()));
        deleteTree(matrixDir.toPath());   // only this run's matrix rows: the rest of out/ is left alone
        Files.createDirectories(matrixDir.toPath());
        if (rows.isEmpty()) {
            // like an empty file shard: green, and an empty merged report, so merge-reports never picks up a stale one
            out.println("  " + (sh == null ? "no rows" : sh.describe() + " received no rows (more shards than rows)") + ": nothing to run");
            Map<String, Object> extras = new LinkedHashMap<String, Object>();
            extras.put("durationMs", 0L);
            extras.put("shard", sh == null ? null : sh.toString());
            extras.put("matrix", describe(spec, all.size(), rows, o.exitCodes));
            o.summary = ReportMerger.merge(new ArrayList<File>(), outDir, extras, true);
            o.mergedDir = outDir;
            o.exitCode = 0;
            return o;
        }

        long start = System.currentTimeMillis();
        List<File> dirs = new ArrayList<File>();
        int slo = 0, crashed = 0;
        for (MatrixRow r : rows) {
            out.println();
            out.println("-- matrix row " + (r.index + 1) + "/" + all.size() + ": " + Redactor.mask(r.label) + "  [" + r.id + "] --");
            File rowDir = new File(matrixDir, r.dirName());
            Files.createDirectories(rowDir.toPath());
            File rowFile = Files.createTempFile("gatf-matrix-" + r.id + "-", ".json").toFile();
            int rc;
            long t0 = System.currentTimeMillis();
            try {
                restrict(rowFile);
                OM.writeValue(rowFile, MatrixRowOverlay.Row.toJson(r, matrixDir));
                rc = launcher.run(childArgs(args, r), rowFile, cwd);
            } catch (Exception e) {
                // one row's launch failure never stops the others
                err.println("  row " + r.id + " did not start: " + e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + Redactor.mask(e.getMessage())));
                rc = 1;
            } finally {
                Files.deleteIfExists(rowFile.toPath());
            }
            if (rc == TIMED_OUT && spec.rowTimeoutMinutes > 0) {
                err.println("  row " + r.id + " stopped after " + spec.rowTimeoutMinutes + " minute(s) (rowTimeoutMinutes)");
            }
            boolean own = MatrixResults.tag(rowDir, r, rc, System.currentTimeMillis() - t0);
            if (!own) crashed++;
            if (rc == 3) slo++;
            o.exitCodes.put(r.id, rc);
            dirs.add(rowDir);
        }

        Map<String, Object> extras = new LinkedHashMap<String, Object>();
        extras.put("durationMs", System.currentTimeMillis() - start);
        extras.put("shard", sh == null ? null : sh.toString());
        extras.put("matrix", describe(spec, all.size(), rows, o.exitCodes));
        o.summary = ReportMerger.merge(dirs, outDir, extras, true);   // rows linked in place, not copied
        o.mergedDir = outDir;

        ReportMerger.Summary s = o.summary;
        out.println();
        out.println("Matrix: " + rows.size() + " row(s) run" + (sh == null ? "" : " (" + sh.describe() + ")") + "; " + s.total + " tests: "
                + s.passed + " passed, " + s.failed + " failed, " + s.flaky + " flaky, " + s.skipped + " skipped"
                + (crashed > 0 ? "; " + crashed + " row(s) wrote no results" : ""));
        for (MatrixRow r : rows) {
            int rc = o.exitCodes.get(r.id);
            out.println("  " + (rc == 0 ? "ok    " : rc == 3 ? "slo   " : "FAILED") + " " + Redactor.mask(r.label) + "  -> " + "matrix/" + r.dirName());
        }
        for (String w : s.warnings) out.println("  warning: " + Redactor.mask(w));
        out.println("  Report: " + new File(outDir, "index.html").getAbsolutePath());
        out.println("  JSON:   " + new File(outDir, MatrixResults.RESULTS).getAbsolutePath());

        boolean anyFail = s.failed > 0 || s.junitFailures > 0 || s.total == 0 || crashed > 0;
        for (int rc : o.exitCodes.values()) if (rc != 0 && rc != 3) anyFail = true;
        o.exitCode = anyFail ? 1 : slo > 0 ? 3 : 0;
        if (!o.exitCodes.isEmpty() && !o.exitCodes.containsValue(1) && o.exitCodes.values().stream().allMatch(rc -> rc == 2)) {
            o.exitCode = 2;   // Δ240c: every row ran nothing (e.g. a --grep that matches no test): "nothing ran", not a failure
        }
        return o;
    }

    /**
     * Δ218: the console note after the mode: the cartesian size for pairwise or with rules, and what exclude / require
     * dropped ({@code " (cartesian 18, 2 excluded)"}); empty without pairwise and rules, so that line is unchanged.
     */
    static String sizeNote(MatrixSpec spec) {
        List<String> bits = new ArrayList<String>();
        boolean rules = !spec.exclude.isEmpty() || !spec.require.isEmpty();
        if (MatrixSpec.PAIRWISE.equals(spec.mode) || rules) bits.add("cartesian " + spec.cartesianCount());
        if (rules && spec.excludedRows >= 0) bits.add(spec.excludedRows + " excluded");
        if (MatrixSpec.PAIRWISE.equals(spec.mode)) bits.add("seed " + spec.seed);
        return bits.isEmpty() ? "" : " (" + String.join(", ", bits) + ")";
    }

    /** Δ218: {@code ", os linux,windows"} per named axis; empty without them. */
    static String axesNote(MatrixSpec spec) {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<String, List<String>> e : spec.axes.entrySet()) b.append(", ").append(e.getKey()).append(' ').append(String.join(",", e.getValue()));
        return b.toString();
    }

    /** {@code summary.matrix}: mode, sizes, and one entry per row run (id, label, axes, exit code); no data values. */
    static Map<String, Object> describe(MatrixSpec spec, int total, List<MatrixRow> rows, Map<String, Integer> exits) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("mode", spec.mode);
        m.put("total", total);
        // Δ218: the size of every combination, and what the rules dropped, when the run is not plain cartesian
        boolean rules = !spec.exclude.isEmpty() || !spec.require.isEmpty();
        if (MatrixSpec.PAIRWISE.equals(spec.mode) || rules) m.put("cartesian", spec.cartesianCount());
        if (spec.excludedRows >= 0 && rules) m.put("excluded", spec.excludedRows);
        if (MatrixSpec.PAIRWISE.equals(spec.mode)) m.put("seed", spec.seed);
        List<String> axes = new ArrayList<String>();
        if (!spec.profiles.isEmpty()) axes.add("profile");
        if (!spec.browsers.isEmpty()) axes.add("browser");
        axes.addAll(spec.axes.keySet());
        if (!spec.data.isEmpty()) axes.add("row");
        m.put("axes", axes);
        if (spec.idColumn != null) m.put("idColumn", spec.idColumn);
        List<Map<String, Object>> list = new ArrayList<Map<String, Object>>();
        for (MatrixRow r : rows) {
            Map<String, Object> e = new LinkedHashMap<String, Object>();
            e.put("matrixRow", r.id);
            e.put("label", Redactor.mask(r.label));
            if (r.profile != null) e.put("profile", r.profile);
            if (r.browser != null) e.put("browser", r.browser);
            if (!r.axes.isEmpty()) e.put("axes", new LinkedHashMap<String, Object>(r.axes));
            if (r.dataKey != null) e.put("row", Redactor.mask(r.dataKey));
            e.put("dir", "matrix/" + r.dirName());
            e.put("exitCode", exits.get(r.id));
            list.add(e);
        }
        m.put("rows", list);
        return m;
    }

    /** Profiles must be declared, browsers configured, and {@code --env} can't be combined with a profile axis. */
    static void validate(MatrixSpec spec, GatfExecutorConfig cfg, String env) {
        if (!spec.profiles.isEmpty() && env != null && !env.trim().isEmpty()) {
            throw new IllegalArgumentException("--env can't be combined with a matrix that has profiles (each row sets its own)");
        }
        for (String p : spec.profiles) EnvProfiles.select(cfg.getProfiles(), null, p, "--matrix profiles", null);
        if (!spec.browsers.isEmpty()) {
            if (!cfg.isSeleniumExecutor()) throw new IllegalArgumentException("--matrix browsers need a UI (seleasy) config");
            List<String> names = new ArrayList<String>();
            if (cfg.getSeleniumDriverConfigs() != null) {
                for (com.gatf.selenium.SeleniumDriverConfig d : cfg.getSeleniumDriverConfigs()) {
                    if (d != null && d.getName() != null) names.add(d.getName().trim().toLowerCase(Locale.ROOT));
                }
            }
            for (String b : spec.browsers) {
                if (!names.contains(b.trim().toLowerCase(Locale.ROOT))) {
                    throw new IllegalArgumentException("--matrix browser '" + b + "' is not a seleniumDriverConfigs name (configured: " + String.join(", ", names) + ")");
                }
            }
        }
    }

    /**
     * The child's {@code gatf test} arguments: the user's, minus {@code --matrix} and {@code --shard} (the parent deals
     * rows to shards), plus {@code --env <profile>} for a row with a profile, with a {@code json} and {@code junit}
     * reporter (the merge reads them) and without {@code docs} (the parent documents the merged run).
     */
    static List<String> childArgs(String[] args, MatrixRow r) {
        List<String> out = new ArrayList<String>();
        String reporters = null;
        for (int i = 0; i < args.length; i++) {
            String a = args[i];
            String opt = a.startsWith("--") && a.contains("=") ? a.substring(0, a.indexOf('=')) : a;
            boolean inline = !opt.equals(a);
            // as TestCommandArgs reads them: an option that takes a value consumes the next argument, whatever it looks like
            String value = inline ? a.substring(a.indexOf('=') + 1) : VALUE_OPTIONS.contains(opt) && i + 1 < args.length ? args[++i] : null;
            if (opt.equals("--matrix") || opt.equals("--shard")) continue;
            if (opt.equals("--reporter")) {
                reporters = value == null ? "" : value;
                continue;
            }
            out.add(a);
            if (value != null && !inline) out.add(value);
        }
        List<String> rep = new ArrayList<String>();
        if (reporters != null) {
            for (String x : reporters.split(",")) {
                String v = x.trim().toLowerCase(Locale.ROOT);
                if (!v.isEmpty() && !v.equals("none") && !v.equals("docs") && !rep.contains(v)) rep.add(v);
            }
        }
        if (!rep.contains("junit")) rep.add(0, "junit");
        if (!rep.contains("json")) rep.add(1, "json");
        out.add("--reporter");
        out.add(String.join(",", rep));
        if (r.profile != null) {
            out.add("--env");
            out.add(r.profile);
        }
        return out;
    }

    /** The {@code gatf test} options that take a value (TestCommandArgs). */
    static final java.util.Set<String> VALUE_OPTIONS = new java.util.HashSet<String>(java.util.Arrays.asList("--grep", "-g", "--grep-invert", "--tag", "-t",
            "--focus", "--reporter", "--trace", "--retries", "--workers", "-j", "--shard", "--changed", "--coverage-run", "--source-maps", "--load-config",
            "--env", "--matrix"));

    /** Config data providers whose rows are known before the run (inline values, csv files), as {@link com.gatf.docs.DataRows} reads them. */
    static MatrixSpec.Providers providers(GatfExecutorConfig cfg, File testDir) {
        Map<String, String[]> m = new LinkedHashMap<String, String[]>();
        if (cfg.getGatfTestDataConfig() != null && cfg.getGatfTestDataConfig().getProviderTestDataList() != null) {
            for (com.gatf.executor.dataprovider.GatfTestDataProvider p : cfg.getGatfTestDataConfig().getProviderTestDataList()) {
                if (p == null || p.getProviderName() == null) continue;
                String[] a = p.getArgs() == null ? new String[0] : p.getArgs();
                String[] v = new String[a.length + 2];
                v[0] = p.getProviderClass();
                v[1] = p.getProviderProperties();
                System.arraycopy(a, 0, v, 2, a.length);
                m.put(p.getProviderName(), v);
            }
        }
        com.gatf.docs.DataRows dr = com.gatf.docs.DataRows.config(m, testDir);
        return name -> {
            if (!m.containsKey(name)) return null;
            com.gatf.docs.DataRows.Table t = dr.rows("#provider", "\"" + name + "\"", null);
            if (t == null) return null;
            List<Map<String, String>> rows = new ArrayList<Map<String, String>>();
            for (List<String> r : t.rows) {
                Map<String, String> row = new LinkedHashMap<String, String>();
                for (int i = 0; i < t.columns.size(); i++) row.put(t.columns.get(i), i < r.size() ? r.get(i) : "");
                rows.add(row);
            }
            return rows;
        };
    }

    static GatfExecutorConfig load(File f) throws IOException {
        String n = f.getName().toLowerCase(Locale.ROOT);
        if (n.endsWith(".xml")) return XOM.readValue(f, GatfExecutorConfig.class);
        if (n.endsWith(".json")) return OM.readValue(f, GatfExecutorConfig.class);
        throw new IllegalArgumentException("the config must be an .xml or .json file");
    }

    /** The default launcher: {@code java [jvm flags] -Dgatf.matrix.row=<file> -cp <classpath> GatfCli test <args>}. */
    static int launch(List<String> testArgs, File rowFile, File cwd, long timeoutMs) throws Exception {
        List<String> cmd = new ArrayList<String>();
        cmd.add(Paths.get(System.getProperty("java.home"), "bin", "java").toString());
        for (String f : com.gatf.mcp.RunArgs.jvmFlags(java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments())) {
            if (!f.startsWith("-D" + MatrixRowOverlay.PROPERTY + "=")) cmd.add(f);
        }
        cmd.add("-D" + MatrixRowOverlay.PROPERTY + "=" + rowFile.getAbsolutePath());
        cmd.add("-cp");
        cmd.add(System.getProperty("java.class.path"));
        cmd.add("com.gatf.generator.core.GatfCli");
        cmd.add("test");
        cmd.addAll(testArgs);
        Process p = new ProcessBuilder(cmd).directory(cwd).inheritIO().redirectInput(ProcessBuilder.Redirect.PIPE).start();
        p.getOutputStream().close();
        return await(p, timeoutMs);
    }

    /** Exit code for a timed-out row. */
    public static final int TIMED_OUT = 124;

    /**
     * Waits for a row's process; past {@code timeoutMs} (&gt; 0) it kills the process and everything it started
     * (drivers, browsers) and returns {@link #TIMED_OUT}.
     */
    static int await(Process p, long timeoutMs) throws InterruptedException {
        if (timeoutMs <= 0) return p.waitFor();
        if (p.waitFor(timeoutMs, java.util.concurrent.TimeUnit.MILLISECONDS)) return p.exitValue();
        p.descendants().forEach(ProcessHandle::destroyForcibly);
        p.destroyForcibly().waitFor(30, java.util.concurrent.TimeUnit.SECONDS);
        return TIMED_OUT;
    }

    /** Owner-only permissions on the row file (it holds the row's data values) where the file system supports them. */
    private static void restrict(File f) {
        try {
            Files.setPosixFilePermissions(f.toPath(), java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
        } catch (UnsupportedOperationException | IOException e) {
            f.setReadable(false, false);
            f.setReadable(true, true);
        }
    }

    static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<Path>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
