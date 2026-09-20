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
package com.gatf.executor.perf;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;

/**
 * Δ168 (folded in from Δ144): applies a flow load test's concurrent-users settings to ONE run, without editing
 * gatf-config. {@code gatf import flow} / "Load test this flow" save {@code <name>-load.users.xml} (the flow, no
 * perfConfig) and {@code <name>-load.users.loadconfig} (JSON: the load keys). The overlay applies when
 * <ul>
 *  <li>a run's file selection is exactly one test file that has a {@code .loadconfig} beside it (Execute view, or any
 *      caller of {@code doExecute} with that one file), or</li>
 *  <li>{@code gatf test --load-config <file>} names one (that run only; with no file selection it runs only the
 *      companion test file, see {@link #apply(GatfExecutorConfig, List, File)}).</li>
 * </ul>
 * Only the load keys below are accepted; the config object of that run is changed, never the config file.
 */
public final class LoadConfigOverlay {

    public static final String SUFFIX = ".loadconfig";
    public static final String CLI_FLAG = "--load-config";
    public static final Set<String> KEYS = Set.of("loadTestingEnabled", "concurrentUserSimulationNum", "loadTestingTime",
            "concurrentUserRampUpTime", "loadTestingReportSamples");

    private static final ObjectMapper OM = new ObjectMapper();
    private static volatile File pending;

    private LoadConfigOverlay() {}

    /** The overlay file that belongs to {@code testFile}: {@code x.users.xml} → {@code x.users.loadconfig}. */
    public static File sidecarFor(File testFile) {
        String n = testFile.getName().replaceAll("\\.[A-Za-z0-9]+$", "");
        return new File(testFile.getAbsoluteFile().getParentFile(), n + SUFFIX);
    }

    /** Reads and validates an overlay: a JSON object of {@link #KEYS} only, with sane values. */
    public static Map<String, Object> read(File f) throws Exception {
        if (f == null || !f.isFile()) throw new IllegalArgumentException("load config " + f + " does not exist");
        return parse(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), f.getName());
    }

    public static Map<String, Object> parse(String json, String what) throws Exception {
        JsonNode n;
        try {
            n = OM.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException(what + ": not JSON (" + e.getMessage() + ")");
        }
        if (n == null || !n.isObject()) throw new IllegalArgumentException(what + ": expected a JSON object of " + KEYS);
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        for (Iterator<Map.Entry<String, JsonNode>> it = n.fields(); it.hasNext();) {
            Map.Entry<String, JsonNode> e = it.next();
            String k = e.getKey();
            JsonNode v = e.getValue();
            if (!KEYS.contains(k)) throw new IllegalArgumentException(what + ": '" + k + "' is not a load setting (allowed: " + KEYS + ")");
            if (k.equals("loadTestingEnabled")) {
                if (!v.isBoolean()) throw new IllegalArgumentException(what + ": loadTestingEnabled must be true or false");
                m.put(k, v.booleanValue());
                continue;
            }
            if (!v.canConvertToLong() || !v.isIntegralNumber()) throw new IllegalArgumentException(what + ": " + k + " must be a whole number");
            long l = v.longValue();
            long min = k.equals("concurrentUserRampUpTime") ? 0 : 1;
            long max = k.equals("concurrentUserSimulationNum") ? 100_000 : k.equals("loadTestingReportSamples") ? 100 : 7L * 24 * 3600 * 1000;
            if (l < min || l > max) throw new IllegalArgumentException(what + ": " + k + " must be " + min + ".." + max + ", got " + l);
            m.put(k, l);
        }
        return m;
    }

    /** Applies a validated overlay to {@code c} (the run's config object), filling the defaults a load run unboxes. */
    public static void apply(Map<String, Object> m, GatfExecutorConfig c) {
        if (m.containsKey("loadTestingEnabled")) c.setLoadTestingEnabled((Boolean) m.get("loadTestingEnabled"));
        if (m.containsKey("concurrentUserSimulationNum")) c.setConcurrentUserSimulationNum(((Long) m.get("concurrentUserSimulationNum")).intValue());
        if (m.containsKey("loadTestingTime")) c.setLoadTestingTime((Long) m.get("loadTestingTime"));
        if (m.containsKey("concurrentUserRampUpTime")) c.setConcurrentUserRampUpTime((Long) m.get("concurrentUserRampUpTime"));
        if (m.containsKey("loadTestingReportSamples")) c.setLoadTestingReportSamples(((Long) m.get("loadTestingReportSamples")).intValue());
        if (c.getConcurrentUserRampUpTime() == null) c.setConcurrentUserRampUpTime(0L);
        if (c.getLoadTestingReportSamples() == null) c.setLoadTestingReportSamples(3);
        if (c.getRepeatSuiteExecutionNum() == null) c.setRepeatSuiteExecutionNum(0);
        if (c.getConcurrentUserSimulationNum() == null) c.setConcurrentUserSimulationNum(1);
    }

    /**
     * {@code gatf test --load-config <file>}: reads and validates the file now (a bad one is an
     * {@link IllegalArgumentException} before anything runs) and keeps it for the next {@link #applyForRun}. Relative
     * paths resolve against {@code cwd}; null does nothing.
     */
    public static void useForRun(String path, File cwd) {
        if (path == null) return;
        if (path.trim().isEmpty()) throw new IllegalArgumentException(CLI_FLAG + " needs a file");
        File f = new File(path.trim());
        if (!f.isAbsolute() && cwd != null) f = new File(cwd, path.trim());
        try {
            read(f);
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException(CLI_FLAG + " " + path + ": " + e.getMessage(), e);
        }
        pending = f;
    }

    /** The run's test-case directory as {@code AcceptanceTestContext.getResourceFile(testCaseDir)} finds it, or null. */
    public static File testCaseDir(GatfExecutorConfig c) {
        if (c == null || c.getTestCaseDir() == null || c.getTestCaseDir().trim().isEmpty()) return null;
        File d = new File(c.getTestCaseDir().trim());
        if (d.isAbsolute() || c.getTestCasesBasePath() == null) return d;
        return new File(c.getTestCasesBasePath(), c.getTestCaseDir().trim());
    }

    /** What {@link #apply(GatfExecutorConfig, List, File)} did: the note it printed and the run's file selection. */
    public static final class Applied {
        public final String note;
        public final List<String> files;

        Applied(String note, List<String> files) {
            this.note = note;
            this.files = files;
        }
    }

    /**
     * Run-start hook: returns the file selection the run should use (unchanged unless {@code --load-config} narrowed
     * it to its companion test file), after applying the pending {@code --load-config} or the sidecar of a one-file
     * selection to {@code c}.
     */
    public static List<String> applyForRun(GatfExecutorConfig c, List<String> files, File testCaseDir) {
        Applied a = apply(c, files, testCaseDir);
        return a == null ? files : a.files;
    }

    /**
     * The pending {@code --load-config} (once), else the sidecar of a one-file selection; null when nothing applies.
     * A {@code --load-config} with no file selection runs only its companion test file ({@code x.users.loadconfig} →
     * {@code x.users.xml}) when that file is inside {@code testCaseDir}, so the per-step load cases beside it are not
     * replayed by every simulated user; otherwise the settings apply to the whole run.
     */
    public static Applied apply(GatfExecutorConfig c, List<String> files, File testCaseDir) {
        File f = pending;
        pending = null;
        boolean fromCli = f != null;
        if (f == null && files != null && files.size() == 1 && files.get(0) != null && files.get(0).toLowerCase().endsWith(".xml")) {
            String sel = files.get(0).trim();
            File tf = testCaseDir != null && !new File(sel).isAbsolute() ? new File(testCaseDir, sel) : new File(sel);
            File side = sidecarFor(tf);
            if (side.isFile() && (testCaseDir == null || inside(side, testCaseDir) != null)) f = side;
        }
        if (f == null) return null;
        Map<String, Object> m;
        try {
            m = read(f);
        } catch (Exception e) {
            throw new IllegalArgumentException("load config " + f.getName() + ": " + e.getMessage(), e);
        }
        apply(m, c);
        List<String> sel = files;
        String scope = "";
        if (fromCli && (files == null || files.isEmpty()) && !c.isSeleniumExecutor()) {
            String rel = companionIn(f, testCaseDir);
            if (rel != null) {
                sel = new ArrayList<String>();
                sel.add(rel);
                scope = ", running only " + rel;
            }
        }
        String note = "[gatf] load settings from " + f.getName() + " applied to this run only" + scope + ": " + m;
        System.out.println(note);
        return new Applied(note, sel);
    }

    // x.users.loadconfig → x.users.xml relative to testCaseDir (the finder's target-name form), or null
    static String companionIn(File loadConfig, File testCaseDir) {
        if (testCaseDir == null) return null;
        String n = loadConfig.getName();
        if (!n.endsWith(SUFFIX)) return null;
        File xml = new File(loadConfig.getAbsoluteFile().getParentFile(), n.substring(0, n.length() - SUFFIX.length()) + ".xml");
        return xml.isFile() ? inside(xml, testCaseDir) : null;
    }

    // f's path relative to dir when f is inside dir (canonical paths), else null
    static String inside(File f, File dir) {
        try {
            String d = dir.getCanonicalPath() + File.separator;
            String p = f.getCanonicalPath();
            return p.startsWith(d) ? p.substring(d.length()) : null;
        } catch (Exception e) {
            return null;
        }
    }
}
