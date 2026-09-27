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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import com.gatf.export.SelParser;
import com.gatf.export.SelScript;
import com.gatf.export.SelScript.Kind;
import com.gatf.export.SelScript.Step;

/**
 * Q11 / Δ190 — seleasy script → documented test cases (pure; reads the script and the files it includes/imports).
 *
 * <p>Δ190: scripts are parsed with {@link SelParser} (the parser the exporters use, pinned to {@code Command} by the
 * parser-parity test), so every construct the transpiler accepts is documented; each statement reads as its
 * {@code doc} template in commands.json ({@link StepText}). A statement the generator cannot put in words is reported
 * in {@link Report#unknown} (the corpus parity test keeps it at zero).
 *
 * <p>One test case for the script's own top-level steps, plus one per subtest defined in the script (subtests from
 * imported files are only callable). {@code include}d files are inlined, {@code @call "x"} (or a bare {@code x}) is
 * expanded to x's steps, {@code ??} waits and assertions become expected results (numbered against their step),
 * {@code if} / loops become a heading step with their body indented. Leading {@code //} comments give the description
 * and @tags; the comments right above a subtest give that subtest's. Data-provider loops ({@code #sql}, {@code #mongo},
 * {@code #file}, {@code #provider}) give the case a data table, or one case per row ({@link Options#dataRows}).
 */
public final class SelDocs {

    /** Δ190: generation options. */
    public static final class Options {
        public Pattern reqPattern = TestDoc.DEFAULT_REQ;
        /** table: one parameterised case with a data table; expand: one case per data row (when the rows are known). */
        public String dataRows = "table";
        /** Project plugin statement names (lower case); the built-ins are always known. */
        public Set<String> plugins = new HashSet<String>();
        /** Resolves data-provider loop rows before a run (config providers, #file). */
        public DataRows data = DataRows.NONE;
        StepText text;
    }

    /** Δ190: what the generator could not put in words. */
    public static final class Report {
        /** {@code source:line: statement} of every statement with no doc template that is not a plugin or call. */
        public final List<String> unknown = new ArrayList<String>();
        /** Structure the transpiler rejects (an unclosed block, a stray brace): {@code source:line: reason}. */
        public final List<String> problems = new ArrayList<String>();
    }

    /** A parsed file: the script plus its top-level parts. */
    private static final class Parsed {
        final Path file;
        final SelScript script;
        final List<String> header = new ArrayList<String>();
        final List<Step> top = new ArrayList<Step>();
        final List<Step> subtests = new ArrayList<Step>();
        final List<Step> funcs = new ArrayList<Step>();
        final Map<String, Step> hooks = new LinkedHashMap<String, Step>();
        final Map<Step, List<String>> above = new LinkedHashMap<Step, List<String>>();

        Parsed(Path file, SelScript script) {
            this.file = file;
            this.script = script;
        }
    }

    private static final class Callable {
        final Parsed in;
        final Step step;

        Callable(Parsed in, Step step) {
            this.in = in;
            this.step = step;
        }

        String marker() {
            return step.args.get("marker");
        }

        boolean subtest() {
            return step.kind == Kind.SUBTEST;
        }
    }

    /** One documented line: s step, e expected, p precondition, n note. */
    private static final class It {
        final char kind;
        final String text;

        It(char kind, String text) {
            this.kind = kind;
            this.text = text;
        }
    }

    /** The data-provider loops met while expanding one case. */
    private static final class Loops {
        final List<DataRows.Table> tables = new ArrayList<DataRows.Table>();
        final List<String> unresolved = new ArrayList<String>();
        boolean topLevel;
    }

    private final Options o;
    private final Report report;
    private final String source;
    private final StepText text;
    private final Map<String, Callable> callable = new LinkedHashMap<String, Callable>();
    private final Set<Path> visited = new HashSet<Path>();
    private boolean onlyInFile;
    /** Δ190: include / call chains being expanded (cycle guard) and the lines one case may get (fan-out guard). */
    private final java.util.Deque<Path> includes = new java.util.ArrayDeque<Path>();
    private final java.util.Deque<String> calls = new java.util.ArrayDeque<String>();
    static final int MAX_LINES = 2000;
    private boolean truncated;

    private SelDocs(Options o, Report report, String source) {
        this.o = o;
        this.report = report;
        this.source = source;
        this.text = o.text != null ? o.text : StepText.get();
    }

    public static List<TestDoc> fromScript(Path file, String source, String module, Pattern reqPattern) throws IOException {
        Options o = new Options();
        o.reqPattern = reqPattern;
        return fromScript(file, source, module, o, new Report());
    }

    public static List<TestDoc> fromScript(Path file, String source, String module, Options o, Report report) throws IOException {
        return new SelDocs(o, report, source).script(file, module);
    }

    // ---------------------------------------------------------------------------------------------- cases

    private List<TestDoc> script(Path file, String module) throws IOException {
        Parsed p = parse(file);
        visited.add(file.toAbsolutePath().normalize());
        includes.push(file.toAbsolutePath().normalize());   // the script itself: an include of it is a cycle
        collectCallables(p);
        for (Step b : p.subtests) onlyInFile |= "only".equals(b.args.get("marker"));

        List<TestDoc> out = new ArrayList<TestDoc>();
        String headerText = String.join(" ", p.header);
        List<String> pre = new ArrayList<String>();
        List<It> topItems = new ArrayList<It>();
        Loops topLoops = new Loops();
        truncated = false;
        expand(p, p.top, topItems, pre, 0, null, 0, topLoops);
        // E2: beforeAll runs before every case of the script, beforeEach before each subtest: both are preconditions.
        // afterEach / afterAll are cleanup, not part of what a case verifies: left out (no postcondition column).
        List<String> beforeAll = hookSteps(p, p.hooks.get("beforeAll"), "Before all"), beforeEach = hookSteps(p, p.hooks.get("beforeEach"), "Before each");
        boolean hasTopSteps = false;
        for (It it : topItems) if (it.kind == 's' || it.kind == 'e') hasTopSteps = true;

        if (hasTopSteps || p.subtests.isEmpty()) {
            TestDoc d = doc(module, null, title(file, p.header), headerText);
            d.description = description(p.header);
            d.preconditions.addAll(pre);
            d.preconditions.addAll(beforeAll);
            fill(d, topItems);
            out.addAll(withData(d, topLoops));
        }
        for (Step b : p.subtests) {
            String name = b.text;
            List<String> cm = p.above.containsKey(b) ? p.above.get(b) : new ArrayList<String>();
            TestDoc d = doc(module, name, name, headerText + " " + String.join(" ", cm));
            if (!cm.isEmpty()) d.description = clean(String.join(" ", cm));
            d.preconditions.addAll(pre);
            d.preconditions.addAll(beforeAll);
            d.preconditions.addAll(beforeEach);
            List<It> items = new ArrayList<It>();
            Loops loops = new Loops();
            truncated = false;
            expand(p, b.children, items, d.preconditions, 0, null, 0, loops);
            fill(d, items);
            String marker = b.args.get("marker");
            if ("skip".equals(marker) || "fixme".equals(marker)) {
                // E2: reported as skipped by every run (the reason is the marker)
                d.status = "skipped";
                d.description = ("Skipped: marked " + marker + " in the script." + (d.description.isEmpty() ? "" : " " + d.description));
            } else if ("only".equals(marker)) {
                d.description = ("Marked only: the script's other subtests are skipped." + (d.description.isEmpty() ? "" : " " + d.description));
            }
            out.addAll(withData(d, loops));
        }
        return out;
    }

    /** Δ190: the case's data rows: a data table (default) or one case per row (expand, rows known, loop at the top). */
    private List<TestDoc> withData(TestDoc d, Loops loops) {
        List<TestDoc> out = new ArrayList<TestDoc>();
        DataRows.Table t = loops.tables.isEmpty() ? null : loops.tables.get(0);
        for (String u : loops.unresolved) d.preconditions.add(DocsRedact.text("Data: " + u));
        if (t == null) {
            out.add(d);
            return out;
        }
        t.maskCredentials();
        d.dataSource = t.source;
        if ("expand".equals(o.dataRows) && loops.topLevel && loops.tables.size() == 1 && !t.rows.isEmpty()) {
            for (int r = 0; r < t.rows.size(); r++) {
                TestDoc c = d.copy();
                c.dataRow = r + 1;
                c.dataRowKey = t.describe(r);
                c.title = d.title + " [row " + (r + 1) + "]";
                c.preconditions.add("Data row " + (r + 1) + " of " + t.source + ": " + t.describe(r));
                out.add(c);
            }
            return out;
        }
        d.dataColumns.addAll(t.columns);
        d.dataRowsTable.addAll(t.rows);
        d.preconditions.add("Repeated for each data row of " + t.source + " (" + t.rows.size() + " row" + (t.rows.size() == 1 ? "" : "s") + ", see Test Data)");
        out.add(d);
        return out;
    }

    /** E2: a hook block's steps and checks as precondition lines ("Before all: Navigate to …"). */
    private List<String> hookSteps(Parsed p, Step hook, String label) {
        List<String> out = new ArrayList<String>();
        if (hook == null) return out;
        List<It> items = new ArrayList<It>();
        expand(p, hook.children, items, out, 0, null, 0, new Loops());
        for (It it : items) if (it.kind == 's' || it.kind == 'e') out.add(label + ": " + it.text);
        return out;
    }

    private TestDoc doc(String module, String name, String title, String tagText) {
        TestDoc d = new TestDoc();
        d.type = "UI";
        d.source = source;
        d.module = module;
        d.name = name;
        d.title = title;
        d.addTags(tagText, o.reqPattern);
        return d;
    }

    /** Δ145b: quoted text blanked, as Command.sanitize masks it, so a quoted '*' '/' never closes a block comment. */
    static String maskQuotes(String s) {
        return s.replaceAll("\"(?:\\\\.|[^\"\\\\])*\"", "\"\"").replaceAll("'(?:\\\\.|[^'\\\\])*'", "''");
    }

    /** First header comment line that is not only tags/decoration, else the file name. */
    private static String title(Path file, List<String> header) {
        for (String h : header) {
            String c = clean(h);
            if (!c.isEmpty()) return c;
        }
        return file.getFileName().toString().replaceAll("\\.sel$", "");
    }

    /** Header comment lines after the one used as the title. */
    private static String description(List<String> header) {
        List<String> rest = new ArrayList<String>();
        boolean titled = false;
        for (String h : header) {
            String c = clean(h);
            if (c.isEmpty()) continue;
            if (!titled) {
                titled = true;
                continue;
            }
            rest.add(c);
        }
        return String.join(" ", rest);
    }

    /** Comment text without tags and box-drawing decoration. */
    static String clean(String comment) {
        return comment.replaceAll("(?<!\\S)@\\S+", "").replaceAll("[─━═—–-]{2,}", "").replaceAll("\\s+", " ").trim();
    }

    private static void fill(TestDoc d, List<It> items) {
        List<String> notes = new ArrayList<String>();
        for (It it : items) {
            if (it.kind == 's') {
                d.steps.add(it.text);
            } else if (it.kind == 'e') {
                d.expected.add((d.steps.isEmpty() ? "" : "(step " + d.steps.size() + ") ") + it.text);
                d.expectedStep.add(d.steps.size());
            } else if (it.kind == 'n') {
                notes.add(it.text);
            }
        }
        if (d.description.isEmpty()) d.description = clean(String.join(" ", notes));
    }

    // ---------------------------------------------------------------------------------------------- parsing

    private Parsed parse(Path file) throws IOException {
        String src = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
        SelScript sc = new SelParser().parse(file.getFileName().toString(), src);
        Parsed p = new Parsed(file, sc);
        boolean inHeader = true;
        List<Step> pending = new ArrayList<Step>();
        for (Step s : sc.steps) {
            if (s.kind == Kind.COMMENT) {
                if ("//".equals(s.keyword)) {
                    if (inHeader) p.header.add(s.text.trim());
                    else pending.add(s);
                }
                continue;
            }
            inHeader = false;
            problems(sc, s);
            if (s.kind == Kind.SUBTEST || s.kind == Kind.FUNC) {
                // the comments right above (no blank line in between) describe it
                List<String> cm = new ArrayList<String>();
                int want = s.line - 1;
                for (int i = pending.size() - 1; i >= 0 && pending.get(i).line == want; i--, want--) cm.add(0, pending.get(i).text.trim());
                p.above.put(s, cm);
                if (s.text != null) (s.kind == Kind.SUBTEST ? p.subtests : p.funcs).add(s);
            } else if (s.kind == Kind.HOOK) {
                p.hooks.putIfAbsent(s.keyword, s);
            } else {
                p.top.add(s);
            }
            pending.clear();
        }
        return p;
    }

    /** Structure the transpiler rejects, as SelParser marks it. */
    private void problems(SelScript sc, Step s) {
        if (s.reason != null && (s.reason.contains("block is not closed") || s.reason.startsWith("closing brace without")
                || s.reason.startsWith("no '{' block") || s.reason.startsWith("a block with no statement") || s.reason.startsWith("'{' must stand alone"))) {
            report.problems.add(where(sc, s) + s.reason);
        }
        for (Step c : s.children) problems(sc, c);
    }

    private String where(SelScript sc, Step s) {
        String f = sc.name;
        String src = source.replace('\\', '/');
        String file = src.endsWith("/" + f) || src.equals(f) ? source : f;
        return file + ":" + s.line + ": ";
    }

    private void collectCallables(Parsed p) {
        for (Step b : p.subtests) callable.putIfAbsent(b.text, new Callable(p, b));
        for (Step b : p.funcs) callable.putIfAbsent(b.text, new Callable(p, b));
        for (Step t : p.top) {
            if ("import".equals(t.keyword) || "include".equals(t.keyword)) {
                Path f = resolve(p.file, StepText.rest(p.script, t, t.keyword));
                if (f != null && visited.add(f.toAbsolutePath().normalize())) {
                    try {
                        collectCallables(parse(f));
                    } catch (IOException e) {
                        // unreadable import: its subtests stay unexpanded
                    }
                }
            }
        }
    }

    private static Path resolve(Path from, String ref) {
        String r = unquote(ref.trim());
        if (r.isEmpty()) return null;
        Path p = from.toAbsolutePath().getParent().resolve(r).normalize();
        return Files.isRegularFile(p) ? p : null;
    }

    private static final Set<String> LOOPS = new LinkedHashSet<String>(java.util.Arrays.asList("#", "##", "loop over", "readfile", "#readfile",
            "#counter", "#c", "#tp", "#transient-provider"));
    static final Set<String> DATA_LOOPS = new LinkedHashSet<String>(java.util.Arrays.asList("#sql", "#mongo", "#file", "#provider", "#p",
            "#provider-sf", "#p-sf", "#optional", "#o"));

    /**
     * Statements → items. Includes are inlined, {@code @call} expanded (depth-limited), config/props loads recorded as
     * preconditions, control flow as a heading with its body indented.
     */
    private void expand(Parsed in, List<Step> steps, List<It> out, List<String> pre, int depth, String prefix, int indent, Loops loops) {
        for (Step s : steps) {
            if (s.kind == Kind.COMMENT) continue;
            if (out.size() >= MAX_LINES) {
                // a func calling others many times fans out exponentially: a document stops here, says so once
                if (!truncated) report.problems.add(where(in.script, s) + "more than " + MAX_LINES + " steps from nested @call / include: the case is cut there");
                truncated = true;
                return;
            }
            String kw = StepText.keyword(s);
            if ("include".equals(kw)) {
                String ref = StepText.rest(in.script, s, "include");
                Path f = resolve(in.file, ref);
                Path key = f == null ? null : f.toAbsolutePath().normalize();
                if (key != null && (includes.contains(key) || key.equals(in.file.toAbsolutePath().normalize()))) {
                    report.problems.add(where(in.script, s) + "include cycle: " + unquote(ref) + " includes itself (directly or through another file)");
                } else if (f != null && depth < 5) {
                    try {
                        Parsed inc = parse(f);
                        includes.push(key);
                        try {
                            expand(inc, inc.top, out, pre, depth + 1, prefix, indent, loops);
                        } finally {
                            includes.pop();
                        }
                        continue;
                    } catch (IOException e) {
                        // falls through to the plain step
                    }
                }
                out.add(item('s', "Run the steps in " + unquote(ref), prefix, indent));
                continue;
            }
            if ("import".equals(kw) || s.kind == Kind.SUBTEST || s.kind == Kind.FUNC || s.kind == Kind.HOOK) continue;
            if (s.kind == Kind.CALL || (kw == null && callable.containsKey(unquote(firstWord(in.script, s))))) {
                String name = s.kind == Kind.CALL ? s.text : unquote(firstWord(in.script, s));
                Callable b = callable.get(name);
                if (b != null && ("skip".equals(b.marker()) || "fixme".equals(b.marker()) || (onlyInFile && b.marker() == null && b.subtest()))) {
                    continue;   // E2: not run (reported as skipped): its steps are not part of the caller's
                }
                // a called subtest's data loops belong to its own case, not the caller's; a recursive call is one step
                if (b != null && depth < 5 && !calls.contains(name)) {
                    calls.push(name);
                    try {
                        expand(b.in, b.step.children, out, pre, depth + 1, name, indent, new Loops());
                    } finally {
                        calls.pop();
                    }
                } else {
                    out.add(item('s', "Perform \"" + name + "\"" + (calls.contains(name) ? " again (recursive call)" : ""), prefix, indent));
                }
                continue;
            }
            if (s.kind == Kind.WARN && s.text != null && SelSkeleton.unvalue(s.text).startsWith(SelSkeleton.TODO + " ")) {
                // Δ190: a skeleton's TODO line reads as the manual step / check it stands for
                String t = SelSkeleton.unvalue(s.text).substring(SelSkeleton.TODO.length()).trim();
                boolean check = t.startsWith(SelSkeleton.CHECK);
                out.add(item(check ? 'e' : 's', check ? t.substring(SelSkeleton.CHECK.length()).trim() : t, prefix, indent));
                continue;
            }
            StepText.Item it = text.render(in.script, s, o.plugins, callable.keySet());
            if (DATA_LOOPS.contains(kw)) {
                DataRows.Table t = o.data.rows(kw, StepText.rest(in.script, s, kw), in.file);
                if (t != null) {
                    loops.tables.add(t);
                    if (indent == 0 && depth == 0) loops.topLevel = true;
                } else {
                    loops.unresolved.add(dataNote(kw, StepText.rest(in.script, s, kw)));
                }
            }
            if (it.type == StepText.Item.Type.UNKNOWN) report.unknown.add(where(in.script, s) + it.text);
            if (it.type == StepText.Item.Type.PRE) {
                pre.add(DocsRedact.text(it.text));
                continue;
            }
            boolean block = s.hasBlock && !s.rawBlock && !s.children.isEmpty();
            switch (it.type) {
                case STEP: case UNKNOWN: out.add(item('s', it.text, prefix, indent)); break;
                case EXPECT: out.add(item('e', it.text, prefix, indent)); break;
                case NOTE: out.add(new It('n', it.text)); break;
                default: break;
            }
            if (block) expand(in, s.children, out, pre, depth, prefix, it.type == StepText.Item.Type.NONE ? indent : indent + 1, loops);
        }
    }

    private static String dataNote(String kw, String spec) {
        switch (kw) {
            case "#sql": return "rows of SQL query " + spec + " (read at run time)";
            case "#mongo": return "rows of MongoDB query " + spec + " (read at run time)";
            case "#file": return "rows of data file " + spec + " (not readable before the run)";
            default: return "rows of data provider " + spec + " (not known before the run)";
        }
    }

    private static It item(char kind, String text, String prefix, int indent) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < indent; i++) b.append("↳ ");
        if (prefix != null) b.append('[').append(prefix).append("] ");
        return new It(kind, b.append(DocsRedact.text(text)).toString());   // Δ190: no credential in a document
    }

    private static String firstWord(SelScript sc, Step s) {
        return StepText.raw(sc, s).split("[\\t ]+", 2)[0];
    }

    static String unquote(String s) {
        String t = s.trim();
        if (t.length() >= 2 && (t.charAt(0) == '"' || t.charAt(0) == '\'') && t.charAt(t.length() - 1) == t.charAt(0)) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }
}
