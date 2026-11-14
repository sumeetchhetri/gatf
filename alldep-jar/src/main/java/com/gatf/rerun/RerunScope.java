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
package com.gatf.rerun;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ235: {@code --last-failed} at subtest granularity. A script <b>supports running one subtest</b> when the config
 * runs each top-level subtest in its own browser context ({@code browserContexts: subtest}, H3: GATF's isolation model
 * for subtests); {@code -Dgatf.lastFailed.subtests=false} turns narrowing off. For such a script only the failed
 * subtests (and the ones that did not run after the failure) are called; every other subtest of the script is reported
 * as skipped ({@link #REASON}) without running, exactly as an {@code only} marker skips them. Hooks, {@code func}s,
 * subtests imported from other files and the script's own statements always run. Any other script re-runs whole.
 * <p>
 * The CLI (or the console's Re-run failed) {@link #request requests} rows per script path; the executor
 * {@link #bind binds} each compiled script class to its plan; {@code SeleniumTest} asks {@link #skips} before it calls a
 * subtest. The decision ({@link #plan}) is pure.
 */
public final class RerunScope {

    /** The skip reason shown on a subtest that {@code --last-failed} did not select. */
    public static final String REASON = "not re-run (--last-failed)";

    /** One script's plan: its own declared subtests and the ones to run. */
    public static final class Plan {
        public final Set<String> declared, keep;
        Plan(Set<String> declared, Set<String> keep) {
            this.declared = Collections.unmodifiableSet(declared);
            this.keep = Collections.unmodifiableSet(keep);
        }
        /** True when this plan leaves out at least one declared subtest. */
        public boolean narrows() { return !keep.containsAll(declared); }
    }

    private static volatile Map<String, Set<String>> requested = Collections.emptyMap();
    private static final ThreadLocal<Map<String, Set<String>>> THREAD = new ThreadLocal<Map<String, Set<String>>>();
    private static final Map<String, Plan> BY_CLASS = new ConcurrentHashMap<String, Plan>();
    private static final Map<String, Plan> BY_SCRIPT = new ConcurrentHashMap<String, Plan>();

    private RerunScope() {}

    /** CLI: the subtest rows to re-run per script path ({@link FailedSelection#subtestRows()}); empty set = whole script. */
    public static void request(Map<String, Set<String>> rows) {
        requested = rows == null ? Collections.<String, Set<String>>emptyMap() : copy(rows);
    }

    /** Console: as {@link #request}, for the run on this thread only (null clears it and this run's bindings). */
    public static void requestForThread(Map<String, Set<String>> rows) {
        if (rows == null) {
            THREAD.remove();
            BY_CLASS.clear();
            BY_SCRIPT.clear();
        } else {
            THREAD.set(copy(rows));
        }
    }

    /** Forgets every request and binding. */
    public static void clear() {
        requested = Collections.emptyMap();
        THREAD.remove();
        BY_CLASS.clear();
        BY_SCRIPT.clear();
    }

    private static Map<String, Set<String>> copy(Map<String, Set<String>> rows) {
        Map<String, Set<String>> m = new LinkedHashMap<String, Set<String>>();
        for (Map.Entry<String, Set<String>> e : rows.entrySet()) {
            if (e.getKey() != null) m.put(norm(e.getKey()), e.getValue() == null ? Collections.<String>emptySet() : new LinkedHashSet<String>(e.getValue()));
        }
        return m;
    }

    private static Map<String, Set<String>> active() {
        Map<String, Set<String>> t = THREAD.get();
        return t != null ? t : requested;
    }

    static String norm(String p) { return p.replace('\\', '/'); }

    /** True when a re-run asked for subtest plans (this thread's console run, or the CLI process). */
    public static boolean isRequested() { return !active().isEmpty(); }

    /**
     * Executor: {@code script} (its configured path) compiled to {@code className}; {@code source} is the .sel file and
     * {@code contextMode} the config's {@code browserContextMode()}. Returns a line for the console when the script
     * runs only some subtests, else null. Never throws (an unreadable script simply re-runs whole).
     */
    public static String bind(String script, String className, File source, String contextMode) {
        Map<String, Set<String>> req = active();
        if (req.isEmpty() || script == null || className == null) return null;
        Set<String> rows = req.get(norm(script));
        if (rows == null) return null;
        List<String> lines;
        try {
            lines = source != null && source.isFile() ? Files.readAllLines(source.toPath(), StandardCharsets.UTF_8) : null;
        } catch (IOException | RuntimeException e) {
            lines = null;
        }
        Plan p = plan(lines, rows, "subtest".equalsIgnoreCase(contextMode == null ? "" : contextMode.trim()));
        BY_SCRIPT.remove(norm(script));
        if (p == null) {
            BY_CLASS.remove(className);
            return null;
        }
        BY_CLASS.put(className, p);
        BY_SCRIPT.put(norm(script), p);
        return "--last-failed: " + norm(script) + " runs subtest" + (p.keep.size() == 1 ? " " : "s ") + String.join(", ", quoted(p.keep))
                + " (" + (p.declared.size() - p.keep.size()) + " other" + (p.declared.size() - p.keep.size() == 1 ? "" : "s") + " skipped)";
    }

    private static List<String> quoted(Collection<String> c) {
        List<String> out = new ArrayList<String>();
        for (String s : c) out.add('"' + s + '"');
        return out;
    }

    /**
     * The subtest plan for one script, or null when the whole script must run: it does not support running one subtest,
     * the rows name no subtest, a row is not one of the script's own subtests, or every subtest is selected anyway.
     * @param lines        the script source (null = unreadable)
     * @param rows         report subtest rows ("login (1)", "cart (2) (sku:9)", "(p@1) "-suffixed data-driven rows, or a
     *                     bare "export" for a call that was never reached)
     * @param perSubtestContexts the config's {@code browserContexts} is {@code subtest}
     */
    public static Plan plan(List<String> lines, Collection<String> rows, boolean perSubtestContexts) {
        if (lines == null || rows == null || rows.isEmpty()) return null;
        if (!perSubtestContexts || "false".equalsIgnoreCase(System.getProperty("gatf.lastFailed.subtests", "").trim())) return null;
        Set<String> declared = declaredSubtests(lines);
        if (declared.isEmpty()) return null;
        Set<String> keep = new LinkedHashSet<String>();
        for (String r : rows) {
            String b = baseName(r, declared);
            if (b == null) return null;   // a row this file does not declare (imported subtest, renamed since): run it all
            keep.add(b);
        }
        Plan p = new Plan(declared, keep);
        return p.narrows() ? p : null;
    }

    /**
     * The declared subtest a report row or call name belongs to: the longest declared name {@code D} with
     * {@code row == D} or {@code row} starting with {@code D + " ("}; null when none.
     */
    public static String baseName(String row, Collection<String> declared) {
        if (row == null) return null;
        String r = row.trim();
        String best = null;
        for (String d : declared) {
            if ((r.equals(d) || r.startsWith(d + " (")) && (best == null || d.length() > best.length())) best = d;
        }
        return best;
    }

    /** {@code subtest "name"} declarations of this file (with or without an {@code only} / {@code skip} / {@code fixme} marker). */
    static final Pattern SUBTEST = Pattern.compile("^\\s*(?:(?:only|skip|fixme)\\s+)?subtest\\s+(\"(?:[^\"\\\\]|\\\\.)+\"|[^\\s{]+)", Pattern.CASE_INSENSITIVE);
    /** {@code [tag]} parts of a subtest name, which SubTestCommand strips from the name. */
    static final Pattern NAME_TAG = Pattern.compile("\\[[^\\]]*\\]");

    public static Set<String> declaredSubtests(List<String> lines) {
        Set<String> out = new LinkedHashSet<String>();
        boolean block = false;
        for (String l : lines) {
            String t = l.trim();
            if (block) {
                if (t.contains("*/")) block = false;
                continue;
            }
            if (t.startsWith("/*")) {
                if (!t.contains("*/")) block = true;
                continue;
            }
            if (t.startsWith("//")) continue;
            Matcher m = SUBTEST.matcher(l);
            if (!m.find()) continue;
            String n = m.group(1);
            if (n.startsWith("\"")) n = n.substring(1, n.length() - 1).replace("\\\"", "\"");
            n = NAME_TAG.matcher(n).replaceAll("").trim();
            if (!n.isEmpty()) out.add(n);
        }
        return out;
    }

    /**
     * {@code SeleniumTest}: should this call of a subtest be skipped? {@code call} is the generated call name
     * ({@code "<name> (<n>)"}, plus {@code " (<args>)"}); hooks ("beforeEach") and funcs never match a declared subtest.
     */
    public static boolean skips(String className, String call) {
        if (BY_CLASS.isEmpty() || className == null) return false;
        Plan p = BY_CLASS.get(className);
        if (p == null) return false;
        String b = baseName(call, p.declared);
        return b != null && !p.keep.contains(b);
    }

    /** The declared subtest name of a skipped call (for its report row). */
    public static String subtestName(String className, String call) {
        Plan p = className == null ? null : BY_CLASS.get(className);
        String b = p == null ? null : baseName(call, p.declared);
        return b != null ? b : call;
    }

    /** Merge: true when a re-run row of {@code script} was skipped by its plan (so the earlier result stands). */
    public static boolean skippedByPlan(Plan p, String row) {
        if (p == null) return false;
        String b = baseName(row, p.declared);
        return b != null && !p.keep.contains(b);
    }

    /** The subtest plans bound so far, by script path (the merged report keeps the earlier result of a skipped row). */
    public static Map<String, Plan> plansByScript() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, Plan>(BY_SCRIPT));
    }
}
