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
import java.util.ArrayList;
import java.util.List;

/**
 * Q7: arguments of {@code gatf test} (the one documented entry point for CLI runs):
 * <pre>
 *   gatf test [config] [--grep RE]... [--grep-invert RE]... [--tag T]... [--focus RE]... [--reporter junit,json,github,docs|none]
 *             [--trace off|on|retain-on-failure|on-first-retry] [--retries N] [--workers N|N%] [--shard i/n] [--forbid-only] [--update-snapshots]
 *             [--watch] [--changed git-range [--explain] [--coverage-run dir] [--source-maps dir]] [--env NAME]
 *             [--matrix spec.json|profiles=a,b;browsers=x,y] [--fail-on-warned] [--last-failed[=warned] [--from report]]
 *             [--shuffle [seed]]
 * </pre>
 * The config defaults to gatf-config.json, else gatf-config.xml, in the working directory. Whether the suite is
 * API or UI comes from the config's isSeleniumExecutor, exactly as for -executor / -selenium. Pure parsing; no side
 * effects, so it is unit-testable.
 */
public final class TestCommandArgs {

    public String config;
    public final List<String> grep = new ArrayList<String>();
    public final List<String> grepInvert = new ArrayList<String>();
    public final List<String> tags = new ArrayList<String>();
    /** Δ181 (Δ142 carry): --focus RE: also required (AND) on top of --grep/--tag; what --watch uses for focused re-runs. */
    public final List<String> focus = new ArrayList<String>();
    public String reporters;
    public String traceMode;
    public Integer retries;
    public Integer workers;
    /** E10: --forbid-only: a subtest marked {@code only} fails the run (null = the config's forbidOnly). */
    public Boolean forbidOnly;
    /** M7: --shard i/n (1-based); null = run every file. */
    public String shard;
    /** M9: --update-snapshots: rewrite `screenshot compare` baselines (null = the config's updateSnapshots). */
    public Boolean updateSnapshots;
    /** M15: --watch: re-run on save (changed scripts + last failures), Enter = everything with failures first. */
    public boolean watch;
    /** Δ156: --changed &lt;git-range&gt;: run only the UI scripts the change can reach (null = every script). */
    public String changed;
    /** Δ156: --explain (with --changed): print the selection with a reason per script and run nothing. */
    public boolean explain;
    /** Δ156: --coverage-run &lt;dir&gt;: the run folder whose traces form the coverage index (default: the newest one). */
    public String coverageRun;
    /** Δ156: --source-maps &lt;dir&gt;: the build output holding the scripts' external .map files. */
    public String sourceMaps;
    /** Δ173: --env NAME: the environment profile to overlay on the config (null = GATF_ENV, else defaultProfile). */
    public String env;
    /** Δ168: --load-config &lt;file&gt;: a flow load test's concurrent-users settings (.loadconfig), for this run only. */
    public String loadConfig;
    /** Δ175: --matrix &lt;spec&gt;: run once per matrix row (profiles × browsers × data rows), see MatrixSpec; null = a normal run. */
    public String matrix;
    /** 6.0: --fail-on-warned: a warned test (passed, a warn checkpoint fired) fails the run (null = -Dgatf.failOnWarned). Δ234: renamed from --fail-on-degraded, kept as an alias. */
    public Boolean failOnWarned;
    /** Δ235: --last-failed[=failed|warned]: run only the previous run's failed (and, with =warned, warned) tests; null = off. */
    public String lastFailed;
    /** Δ235: --from &lt;report.json|junit.xml&gt;: the report --last-failed reads (default: the config's out/gatf-results.json). */
    public String from;
    /** Δ236: --shuffle [seed]: run scripts and API cases in a seeded random order (Δ240d: @calls in a script keep their order). */
    public boolean shuffle;
    /** Δ236: the seed given to --shuffle (null with a bare --shuffle: gatf test picks one and prints it). */
    public Long shuffleSeed;

    public static final String USAGE =
            "gatf test [config] [--grep RE]... [--grep-invert RE]... [--tag T]... [--focus RE]... [--reporter junit,json,github,docs|none]\n"
          + "          [--trace off|on|retain-on-failure|on-first-retry] [--retries N] [--workers N|N%] [--shard i/n] [--forbid-only]\n"
          + "          [--update-snapshots] [--watch] [--changed <git-range> [--explain] [--coverage-run dir] [--source-maps dir]]\n"
          + "          [--env NAME] [--load-config file] [--matrix <spec.json|profiles=a,b;browsers=x,y>] [--fail-on-warned]\n"
          + "          [--last-failed[=warned] [--from <gatf-results.json|gatf-junit.xml>]] [--shuffle [seed]]";

    /** Parses {@code args} (everything after "test"). Throws IllegalArgumentException with a usage message on error. */
    public static TestCommandArgs parse(String[] args, File cwd) {
        TestCommandArgs a = new TestCommandArgs();
        for (int i = 0; i < args.length; i++) {
            String s = args[i];
            String v = null;
            int eq = s.startsWith("--") ? s.indexOf('=') : -1;
            if (eq > 0) {                       // --grep=foo form
                v = s.substring(eq + 1);
                s = s.substring(0, eq);
            }
            switch (s) {
                case "--grep": case "-g":          a.grep.add(val(args, i, s, v)); break;
                case "--grep-invert":              a.grepInvert.add(val(args, i, s, v)); break;
                case "--tag": case "-t":           a.tags.add(val(args, i, s, v)); break;
                case "--focus":                    a.focus.add(val(args, i, s, v)); break;          // Δ181: AND with --grep/--tag
                case "--reporter":                 a.reporters = val(args, i, s, v); break;
                case "--trace":                    a.traceMode = val(args, i, s, v); break;
                case "--retries":                  a.retries = num(val(args, i, s, v), s); break;
                case "--workers": case "-j":       a.workers = com.gatf.executor.core.ShardSplitter.resolveWorkers(val(args, i, s, v), Runtime.getRuntime().availableProcessors()); break;   // M7: N or N%
                case "--shard":                    a.shard = val(args, i, s, v); com.gatf.executor.core.ShardSplitter.parse(a.shard); break;   // M7: validated here
                case "--update-snapshots": case "-u": a.updateSnapshots = v == null || Boolean.parseBoolean(v.trim()); continue;   // M9: a flag
                case "--watch":                    a.watch = v == null || Boolean.parseBoolean(v.trim()); continue;   // M15: a flag
                case "--forbid-only":              a.forbidOnly = v == null || Boolean.parseBoolean(v.trim()); continue;   // a flag: no value argument
                case "--fail-on-degraded":   // Δ234: deprecated 6.0 pre-release alias of --fail-on-warned
                case "--fail-on-warned":           a.failOnWarned = v == null || Boolean.parseBoolean(v.trim()); continue;   // 6.0: a flag
                case "--changed":                  a.changed = val(args, i, s, v); break;          // Δ156: test-impact selection
                case "--coverage-run":             a.coverageRun = val(args, i, s, v); break;
                case "--source-maps":              a.sourceMaps = val(args, i, s, v); break;
                case "--load-config":              a.loadConfig = val(args, i, s, v); break;       // Δ168: run-scoped load settings
                case "--explain":                  a.explain = v == null || Boolean.parseBoolean(v.trim()); continue;   // a flag
                case "--env":                      a.env = com.gatf.executor.env.EnvProfiles.checkName(val(args, i, s, v), "--env"); break;   // Δ173
                case "--matrix":                   a.matrix = val(args, i, s, v); break;          // Δ175: data-matrix run
                case "--last-failed":              a.lastFailed = com.gatf.rerun.FailedSelection.Mode.of(v).name().toLowerCase(java.util.Locale.ROOT); continue;   // Δ235: a flag, =warned optional
                case "--from":                     a.from = val(args, i, s, v); break;            // Δ235: the report --last-failed reads
                case "--shuffle":                                                                   // Δ236: optional numeric seed
                    a.shuffle = true;
                    if (v != null) {
                        a.shuffleSeed = com.gatf.order.Shuffler.parseSeed(v, s);
                    } else if (i + 1 < args.length && args[i + 1].matches("[+-]?[0-9]+")) {
                        a.shuffleSeed = com.gatf.order.Shuffler.parseSeed(args[++i], s);
                    }
                    continue;
                default:
                    if (s.startsWith("-")) throw new IllegalArgumentException("Unknown option " + s + "\n" + USAGE);
                    if (a.config != null) throw new IllegalArgumentException("Only one config file may be given (got " + a.config + " and " + s + ")\n" + USAGE);
                    a.config = s;
                    continue;
            }
            if (v == null) i++;                 // the value was the next argument
        }
        if (a.config == null) {
            for (String d : new String[] { "gatf-config.json", "gatf-config.xml" }) {
                if (new File(cwd, d).isFile()) { a.config = d; break; }
            }
            if (a.config == null) {
                throw new IllegalArgumentException("No config given and no gatf-config.json / gatf-config.xml in " + cwd.getAbsolutePath() + "\n" + USAGE);
            }
        }
        if (a.retries != null && a.retries < 0) throw new IllegalArgumentException("--retries must be >= 0");
        if (a.workers != null && a.workers < 1) throw new IllegalArgumentException("--workers must be >= 1");
        if (a.changed == null && (a.explain || a.coverageRun != null || a.sourceMaps != null)) {
            throw new IllegalArgumentException("--explain, --coverage-run and --source-maps only apply with --changed <git-range>\n" + USAGE);
        }
        if (a.changed != null && a.watch) throw new IllegalArgumentException("--changed and --watch can't be combined");
        if (a.watch && !a.focus.isEmpty()) throw new IllegalArgumentException("--focus can't be combined with --watch (watch sets it for each re-run)");
        if (a.matrix != null && a.matrix.trim().isEmpty()) throw new IllegalArgumentException("--matrix needs a spec file or profiles=..;browsers=..\n" + USAGE);
        if (a.matrix != null && a.watch) throw new IllegalArgumentException("--matrix and --watch can't be combined");
        // Δ235: --last-failed narrows one normal run; --focus would OR with its selection, the others plan their own runs
        if (a.from != null && a.lastFailed == null) throw new IllegalArgumentException("--from only applies with --last-failed\n" + USAGE);
        if (a.from != null && a.from.trim().isEmpty()) throw new IllegalArgumentException("--from needs a report file\n" + USAGE);
        if (a.lastFailed != null) {
            if (a.watch) throw new IllegalArgumentException("--last-failed and --watch can't be combined (watch re-runs failures itself: press f)");
            if (a.matrix != null) throw new IllegalArgumentException("--last-failed and --matrix can't be combined");
            if (a.changed != null) throw new IllegalArgumentException("--last-failed and --changed can't be combined");
            if (!a.focus.isEmpty()) throw new IllegalArgumentException("--last-failed and --focus can't be combined (use --grep / --tag to narrow it)");
        }
        return a;
    }

    /**
     * Δ236: {@code args} with every {@code --shuffle [seed]} replaced by {@code --shuffle=<seed>}, so the child runs of
     * --watch and --matrix replay the same order as the seed this run printed.
     */
    public static String[] pinShuffle(String[] args, long seed) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < args.length; i++) {
            String s = args[i];
            if (s.equals("--shuffle")) {
                if (i + 1 < args.length && args[i + 1].matches("[+-]?[0-9]+")) i++;
                out.add("--shuffle=" + seed);
            } else if (s.startsWith("--shuffle=")) {
                out.add("--shuffle=" + seed);
            } else {
                out.add(s);
            }
        }
        return out.toArray(new String[out.size()]);
    }

    private static String val(String[] args, int i, String opt, String inline) {
        if (inline != null) return inline;
        if (i + 1 >= args.length) throw new IllegalArgumentException(opt + " needs a value\n" + USAGE);
        return args[i + 1];
    }

    private static Integer num(String v, String opt) {
        try {
            return Integer.valueOf(v.trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(opt + " expects a number, got '" + v + "'");
        }
    }
}
