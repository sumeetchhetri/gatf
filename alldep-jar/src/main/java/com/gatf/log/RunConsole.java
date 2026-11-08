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
package com.gatf.log;

import java.io.Console;
import java.io.PrintStream;
import java.lang.reflect.Method;
import java.nio.charset.Charset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.concurrent.atomic.LongAdder;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Playwright-style run reporter for CLI runs. It prints one coloured line per finished test, then a summary:
 * <pre>
 *   ✓  1 [chrome] › ui/login-flow.sel (4.2s)
 *   ✘  2 api/users.xml › Create user (312ms)
 *        Expected status 201 but got 500
 *
 *   1 failed
 *     api/users.xml › Create user
 *   1 passed (6.1s)
 * </pre>
 * Only active once {@link #activate()} is called by the CLI, so UI-server and Maven-mojo runs are unaffected.
 * Per-test lines are suppressed for load / multi-user runs, where each test repeats thousands of times; the report
 * covers those. Every result is also written with full detail to the {@code gatf.run} logger, i.e. the log file.
 */
public final class RunConsole {

    /**
     * 6.0.0: WARNED = passed, but a {@code warn} checkpoint fired in it. It is not a failure: the run exits 0 unless
     * {@code --fail-on-warned} (or {@code -Dgatf.failOnWarned=true}); it does not count as passed in the pass rate.
     */
    public enum Status { PASSED, FAILED, SKIPPED, WARNED }

    private static final Logger LOG = LogManager.getLogger("gatf.run");

    private static volatile boolean active = false;
    private static volatile String filterNote;   // Q5: e.g. "--tag @smoke", shown in the run header
    private static volatile String shard;        // M7: "2/4" for `gatf test --shard 2/4`, else null
    private static volatile int workers = 1;     // M7: worker-pool size of the suite (recorded in gatf-results.json)
    /** Test hook: when set, console output goes here instead of GatfLogging.out(). */
    static volatile PrintStream sink;
    // M7: worker lanes (thread -> 0-based lane, first-seen order) for the report timeline
    private static final Map<String, Integer> lanes = new LinkedHashMap<String, Integer>();
    // M12: @tags per test file (a .sel file's header comments) and per test (an API case's name / description)
    private static final Map<String, List<String>> suiteTags = new java.util.concurrent.ConcurrentHashMap<String, List<String>>();
    private static final Map<String, List<String>> testTags = new java.util.concurrent.ConcurrentHashMap<String, List<String>>();
    private static volatile boolean perTest = true;
    private static String reportDir = null;
    private static long startNanos;
    private static int seq;
    // LongAdder: load / multi-user runs report thousands of results per second from many threads; there we only
    // count (no lock, no per-result log I/O) so the reporter cannot perturb the load being measured
    private static final LongAdder passed = new LongAdder(), failed = new LongAdder(), skipped = new LongAdder(), warned = new LongAdder();
    /** 6.0.0: --fail-on-warned (null = -Dgatf.failOnWarned, default false). */
    private static volatile Boolean failOnWarned;
    // Q4/Q6: per-test records (functional runs only). A selenium retry round re-reports failed scripts under the
    // same key, so the final status is the LAST attempt: failed-then-passed = FLAKY (passes the run, as in Playwright).
    private static final Map<String, Rec> recs = new LinkedHashMap<String, Rec>();
    private static boolean color, unicode;

    /** One test's history across attempts. */
    static final class Rec {
        final String suite, name, title;
        final List<Status> attempts = new ArrayList<Status>();
        long millis;
        String error, detail;
        // Q3: files for this test's LAST attempt (failure screenshot, kept trace.zip); absolute paths
        final List<String> attachments = new ArrayList<String>();
        // M2: soft (??~) assertion failures in the LAST attempt
        int soft;
        // M7: start of the LAST attempt, ms since the run started, and the worker lane that ran it (timeline)
        long startMs;
        int worker;
        // M12: the test's @tags (file header tags + its own), for the report's tag filter
        final List<String> tags = new ArrayList<String>();
        // 6.0.0: the warn checkpoint messages of the LAST attempt (a WARNED test has at least one)
        final List<String> warnings = new ArrayList<String>();
        Rec(String suite, String name, String title) { this.suite = suite; this.name = name; this.title = title; }
        Status last() { return attempts.get(attempts.size() - 1); }
        boolean flaky() { return last() == Status.PASSED && attempts.contains(Status.FAILED); }
    }

    private static final String NL = System.lineSeparator();

    private RunConsole() {}

    /** Turn the reporter on (CLI runs only). */
    public static synchronized void activate() {
        active = true;
        perTest = true;
        startNanos = System.nanoTime();
        seq = 0;
        passed.reset();
        failed.reset();
        skipped.reset();
        warned.reset();
        recs.clear();
        lanes.clear();
        suiteTags.clear();
        testTags.clear();
        workers = 1;
        color = detectColor();
        unicode = detectUnicode();
    }

    public static boolean isActive() { return active; }

    /** True once any test result has been reported in this run. */
    public static boolean hasResults() { return passed.sum() + failed.sum() + skipped.sum() + warned.sum() > 0; }

    /** 6.0.0: {@code --fail-on-warned}: warned tests fail the run (exit 1); null = {@code -Dgatf.failOnWarned}. */
    public static void setFailOnWarned(Boolean b) { failOnWarned = b; }

    public static boolean failOnWarned() {
        Boolean b = failOnWarned;
        if (b != null) return b;
        // Δ234: gatf.failOnDegraded is the deprecated 6.0 pre-release name, read only when gatf.failOnWarned is unset
        return Boolean.getBoolean(System.getProperty("gatf.failOnWarned") != null ? "gatf.failOnWarned" : "gatf.failOnDegraded");
    }

    /** Q5: the active test filter, shown in the run header (null = none). */
    public static void setFilterNote(String note) { filterNote = note; }

    /** M7: the shard this run executes ("2/4"), or null; recorded in gatf-results.json for merge-reports. */
    public static void setShard(String s) { shard = s; }

    static String shard() { return shard; }

    /** M12: the @tags of a whole test file (e.g. a .sel script's header comment tags); empty/null = none. */
    public static void suiteTags(String suite, List<String> tags) {
        if (suite != null && tags != null && !tags.isEmpty()) suiteTags.put(suite, new ArrayList<String>(tags));
    }

    /** M12: the @tags of one test (e.g. an API case's name + description tags), keyed like its result. */
    public static void testTags(String suite, String title, List<String> tags) {
        if (title != null && tags != null && !tags.isEmpty()) testTags.put((suite == null ? "" : suite) + '\u0000' + title, new ArrayList<String>(tags));
    }

    /** Δ173: ", env: staging" (", env: prod (protected)") for the run header; empty when no profile is active. */
    static String envNote() {
        String env = com.gatf.executor.env.EnvProfiles.active();
        return env == null ? "" : ", env: " + env + (com.gatf.executor.env.EnvProfiles.activeProtected() ? " (protected)" : "");
    }

    /** M7: the worker-pool size actually used (the configured workers, capped at the script count). */
    public static void setWorkers(int n) { workers = Math.max(1, n); }

    static int workers() { return workers; }

    private static PrintStream out() {
        PrintStream s = sink;
        return com.gatf.secret.Redactor.guard(s != null ? s : GatfLogging.out()); // Δ174: secrets masked
    }

    /** Q11: the run's report dir (where gatf-results.json is written); null before a suite started. */
    public static String reportDir() { return reportDir; }

    /** True when per-test lines/log entries are wanted, so callers can skip building costly detail strings. */
    public static boolean wantsDetail() { return active && perTest; }

    /** Called when a suite starts executing. {@code perTestLines=false} for load / multi-user runs. */
    public static synchronized void suite(String kind, String outDir, int workers, boolean perTestLines) {
        if (!active) return;
        perTest = perTestLines;
        reportDir = outDir;
        RunConsole.workers = Math.max(1, workers);
        PrintStream o = out();
        o.println();
        o.println(dim("Running GATF " + kind + (workers > 1 ? " tests using " + workers + " workers" : " tests")
                + (perTestLines ? "" : " (load / multi-user run: per-test lines suppressed, see the report)")
                + (filterNote != null ? ", filter: " + filterNote : "")
                + envNote()));
        o.println();
        LOG.info("suite start: kind={} outDir={} workers={} perTestLines={}", kind, outDir, workers, perTestLines);
    }

    /**
     * One finished test.
     * @param title  e.g. {@code api/users.xml › Create user} or {@code [chrome] › ui/login.sel › subtest}
     * @param error  short failure reason (first line is shown on the console), may be null
     * @param detail full detail for the log file (url, status code, stack...), may be null
     */
    public static void result(String title, Status status, long millis, String error, String detail) {
        result(null, null, title, status, millis, error, detail);
    }

    /**
     * One finished test, with the grouping used by the CI reporters: {@code suite} = the test file (JUnit
     * testsuite/classname), {@code name} = the test within it (JUnit testcase). Null suite/name derive from the title.
     */
    public static void result(String suite, String name, String title, Status status, long millis, String error, String detail) {
        result(suite, name, title, status, millis, error, detail, null);
    }

    /** As above, plus {@code attachments}: files for this attempt (failure screenshot, trace.zip), absolute paths. */
    public static void result(String suite, String name, String title, Status status, long millis, String error, String detail,
            List<String> attachments) {
        result(suite, name, title, status, millis, error, detail, attachments, 0);
    }

    /** As above, plus {@code softFailures}: M2 soft ({@code ??~}) assertion failures in this attempt. */
    public static void result(String suite, String name, String title, Status status, long millis, String error, String detail,
            List<String> attachments, int softFailures) {
        result(suite, name, title, status, millis, error, detail, attachments, softFailures, null);
    }

    /** As above, plus {@code warnings}: 6.0.0, the warn checkpoint messages of a WARNED test. */
    public static void result(String suite, String name, String title, Status status, long millis, String error, String detail,
            List<String> attachments, int softFailures, List<String> warnings) {
        if (!active) return;
        // Δ174: what is kept here feeds the console, the CI reports and the run history, so mask it once on the way in
        title = com.gatf.secret.Redactor.mask(title);
        error = com.gatf.secret.Redactor.mask(error);
        detail = com.gatf.secret.Redactor.mask(detail);
        (status == Status.PASSED ? passed : status == Status.FAILED ? failed : status == Status.WARNED ? warned : skipped).increment();
        if (!perTest) return;
        List<String> warns = new ArrayList<String>();
        if (warnings != null) for (String w : warnings) warns.add(com.gatf.secret.Redactor.mask(w));
        line(suite, name, title, status, millis, error, detail, attachments, softFailures, warns);
    }

    private static synchronized void line(String suite, String name, String title, Status status, long millis, String error, String detail,
            List<String> attachments, int softFailures, List<String> warnings) {
        String key = (suite == null ? "" : suite) + '\u0000' + title;
        Rec r = recs.get(key);
        boolean retry = r != null;
        if (r == null) {
            int cut = title.lastIndexOf(" \u203a ");
            r = new Rec(suite != null ? suite : (cut > 0 ? title.substring(0, cut) : "gatf"),
                    name != null ? name : (cut > 0 ? title.substring(cut + 3) : title), title);
            recs.put(key, r);
        }
        r.attempts.add(status);
        r.millis = millis;
        r.error = error;
        r.detail = detail;
        r.attachments.clear();
        if (attachments != null) r.attachments.addAll(attachments);
        r.soft = Math.max(0, softFailures);
        r.warnings.clear();
        r.warnings.addAll(warnings);
        r.startMs = Math.max(0, (System.nanoTime() - startNanos) / 1_000_000L - Math.max(0, millis));
        r.worker = lanes.computeIfAbsent(Thread.currentThread().getName(), k -> lanes.size());
        r.tags.clear();
        for (List<String> src : java.util.Arrays.asList(suiteTags.get(r.suite), testTags.get(key))) {
            if (src != null) for (String t : src) if (!r.tags.contains(t)) r.tags.add(t);
        }
        if (!unicode) title = title.replace('\u203a', '>');
        int n = ++seq;
        if (status == Status.FAILED) {
            LOG.error("FAILED {} ({}ms){}{}", title, millis, error != null ? " - " + error : "", detail != null ? "\n" + detail : "");
        } else if (status == Status.WARNED) {
            LOG.warn("WARNED {} ({}ms) - {}", title, millis, String.join(" | ", warnings));
        } else {
            LOG.info("{} {} ({}ms){}", status, title, millis, detail != null ? "\n" + detail : "");
        }
        // M7: the whole block (result line + error/soft/attachment lines) goes out in ONE write, so lines from
        // parallel workers never interleave, even with other writers on the same stream
        StringBuilder o = new StringBuilder(256);
        String mark = status == Status.PASSED ? green(unicode ? "\u2713" : "ok")
                : status == Status.FAILED ? red(unicode ? "\u2718" : "x")
                : status == Status.WARNED ? yellow("!") : yellow("-");
        String line = "  " + mark + "  " + dim(String.valueOf(n)) + " " + title
                + (status == Status.SKIPPED ? (error != null && !error.trim().isEmpty() ? " " + dim(firstLine(error)) : "")   // M6: skip / fixme / only
                        : " " + dim("(" + dur(millis) + ")"))
                + (retry ? " " + yellow("retry #" + (r.attempts.size() - 1)) : "");
        o.append(line).append(NL);
        if (status == Status.FAILED && error != null && !error.trim().isEmpty()) {
            o.append("       ").append(red(firstLine(error))).append(NL);
        }
        if (status == Status.WARNED) {
            for (String w : r.warnings) o.append("       ").append(yellow("warn: " + firstLine(w))).append(NL);
        }
        if (r.soft > 0 && error != null && error.indexOf('\n') > 0) {
            for (String s : error.substring(error.indexOf('\n') + 1).split("\n")) o.append("       ").append(red(s.trim())).append(NL);
        }
        if (status == Status.FAILED) {
            for (String a : r.attachments) {
                o.append("       ").append(dim((a.endsWith(".zip") ? "trace:      " : "screenshot: ") + a)).append(NL);
            }
        }
        // Wave-4 merge: through Redactor.guard the block reached the stream line by line once any secret was registered
        // in the JVM, so another writer's println could land between a result and its error lines. Mask it first, then
        // hand the stream ONE write (a PrintStream write is atomic against other print/println calls).
        PrintStream base = sink != null ? sink : GatfLogging.out();
        byte[] block = com.gatf.secret.Redactor.mask(o.toString()).getBytes(base.charset());
        base.write(block, 0, block.length);
        base.flush();
        if (!r.attachments.isEmpty()) LOG.info("  attachments: {}", r.attachments);
    }

    /** A selenium retry round is starting (seleniumScriptRetryCount). */
    public static synchronized void retrying(int scripts, int round) {
        if (!active || !perTest) return;
        lanes.clear();   // M7: a retry round runs on a fresh pool: its threads reuse lanes 0..n-1
        out().println();
        out().println(yellow("  Retrying " + scripts + " failed script(s), round " + round));
        LOG.info("retry round {}: {} script(s)", round, scripts);
    }

    private static volatile long lastTotal = -1;
    /** Δ163o: tests counted by the last {@link #finish} (-1 before one ran); 0 = nothing was executed. */
    public static long lastTotal() { return lastTotal; }

    /**
     * Prints the summary and writes the CI reports; returns the number of failed tests, plus the warned ones under
     * --fail-on-warned (the CLI's exit code source).
     */
    public static synchronized int finish() {
        if (!active) return 0;
        active = false;
        PrintStream o = out();
        long ms = (System.nanoTime() - startNanos) / 1_000_000L;
        long passed, failed, skipped, warned, flaky = 0, soft = 0;
        List<String> failures = new ArrayList<String>(), flakies = new ArrayList<String>(), warnedTests = new ArrayList<String>();
        if (!recs.isEmpty()) {   // functional run: final status per test (last attempt)
            passed = failed = skipped = warned = 0;
            for (Rec r : recs.values()) {
                soft += r.soft;
                if (r.flaky()) { flaky++; flakies.add(r.title); }
                else if (r.last() == Status.PASSED) passed++;
                else if (r.last() == Status.FAILED) { failed++; failures.add(r.title); }
                else if (r.last() == Status.WARNED) { warned++; warnedTests.add(r.title + (r.warnings.isEmpty() ? "" : " \u2014 " + firstLine(r.warnings.get(0)))); }
                else skipped++;
            }
        } else {                 // load / multi-user run: counters only
            passed = RunConsole.passed.sum(); failed = RunConsole.failed.sum(); skipped = RunConsole.skipped.sum(); warned = RunConsole.warned.sum();
        }
        long total = passed + failed + skipped + flaky + warned;
        boolean strict = failOnWarned();
        o.println();
        if (total == 0) {
            o.println(yellow("  No tests were executed."));
        }
        if (failed > 0) {
            o.println(red("  " + failed + " failed"));
            if (failures.isEmpty()) o.println(dim("    (per-test detail is in the report)"));
            int shown = 0;
            for (String f : failures) {
                if (shown++ == 20) { o.println(dim("    ... " + (failures.size() - 20) + " more")); break; }
                o.println(red("    " + (unicode ? f : f.replace('\u203a', '>'))));
            }
        }
        if (warned > 0) {
            o.println(yellow("  " + warned + " warned") + dim(strict ? " (--fail-on-warned: these fail the run)" : " (passed with warnings; --fail-on-warned makes them fail the run)"));
            int shown = 0;
            for (String d : warnedTests) {
                if (shown++ == 20) { o.println(dim("    ... " + (warnedTests.size() - 20) + " more")); break; }
                o.println(yellow("    " + (unicode ? d : d.replace('\u203a', '>').replace('\u2014', '-'))));
            }
        }
        if (flaky > 0) {
            o.println(yellow("  " + flaky + " flaky"));
            for (String f : flakies) o.println(yellow("    " + (unicode ? f : f.replace('\u203a', '>'))));
        }
        if (soft > 0) o.println(red("  " + soft + " soft assertion failure(s)"));
        if (skipped > 0) o.println(yellow("  " + skipped + " skipped"));
        if (passed > 0) o.println(green("  " + passed + " passed") + dim(" (" + dur(ms) + ")"));
        else if (total > 0) o.println(dim("  (" + dur(ms) + ")"));
        o.println();
        if (reportDir != null) o.println(dim("  Report: " + reportDir));
        lastTotal = total;
        for (String f : CiReports.write(new ArrayList<Rec>(recs.values()), reportDir, ms, perTest && reportDir != null)) {
            o.println(dim("  " + f));
        }
        o.println(dim("  Log:    " + GatfLogging.logFile()));
        o.println();
        LOG.info("run finished: passed={} failed={} warned={} flaky={} skipped={} in {}ms", passed, failed, warned, flaky, skipped, ms);
        return (int) Math.min(Integer.MAX_VALUE, failed + (strict ? warned : 0));
    }

    /** The run aborted with an exception before completing. */
    public static synchronized void abort(Throwable t) {
        active = false;
        LOG.error("run aborted", t);
        PrintStream o = out();
        o.println();
        o.println(red("  Run aborted: " + (t.getMessage() != null ? firstLine(t.getMessage()) : t.getClass().getName())));
        o.println(dim("  Details: " + GatfLogging.logFile()));
        o.println();
    }

    // ---- formatting ----------------------------------------------------------------------------------------------

    static String dur(long ms) {
        if (ms < 1000) return ms + "ms";
        if (ms < 60_000) return String.format(Locale.ROOT, "%.1fs", ms / 1000.0);
        return (ms / 60_000) + "m " + ((ms % 60_000) / 1000) + "s";
    }

    static String firstLine(String s) {
        String t = s.trim();
        int i = t.indexOf('\n');
        if (i >= 0) t = t.substring(0, i).trim();
        return t.length() > 200 ? t.substring(0, 200) + "\u2026" : t;
    }

    private static String green(String s) { return ansi("32", s); }
    private static String red(String s) { return ansi("31", s); }
    private static String yellow(String s) { return ansi("33", s); }
    private static String dim(String s) { return ansi("2", s); }
    private static String ansi(String code, String s) { return color ? "\u001b[" + code + "m" + s + "\u001b[0m" : s; }

    static boolean detectColor() {
        String mode = System.getProperty("gatf.color", "auto").toLowerCase(Locale.ROOT);
        if (mode.equals("always")) return true;
        if (mode.equals("never")) return false;
        if (System.getenv("NO_COLOR") != null) return false;
        String force = System.getenv("FORCE_COLOR");
        if (force != null) return !force.equals("0");
        if (System.getenv("GITHUB_ACTIONS") != null) return true;          // Actions logs render ANSI
        if (!isTerminal()) return false;
        if (System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows")) {
            // legacy conhost does not interpret ANSI by default; Windows Terminal / VS Code / ConEmu do
            return System.getenv("WT_SESSION") != null || System.getenv("TERM_PROGRAM") != null
                    || System.getenv("ConEmuANSI") != null || System.getenv("TERM") != null;
        }
        return !"dumb".equals(System.getenv("TERM"));
    }

    static boolean isTerminal() {
        Console c = System.console();
        if (c == null) return false;
        try {   // JDK 22+: System.console() is non-null even when redirected; isTerminal() tells the truth
            Method m = Console.class.getMethod("isTerminal");
            return (Boolean) m.invoke(c);
        } catch (NoSuchMethodException e) {
            return true;   // JDK 21: non-null console means an interactive terminal
        } catch (Exception e) {
            return false;
        }
    }

    static boolean detectUnicode() {
        Charset cs = GatfLogging.out().charset();
        return cs.name().toUpperCase(Locale.ROOT).startsWith("UTF");
    }
}
