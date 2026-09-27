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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

import com.gatf.export.SelParser;
import com.gatf.export.SelScript;
import com.gatf.export.SelScript.Kind;
import com.gatf.export.SelScript.Step;
import com.gatf.record.PickLocator;

/**
 * Δ190 — reverse conversion: manual test cases in the Test Cases sheet's columns (xlsx or csv, as {@code gatf docs}
 * writes them or as a team keeps them) → seleasy skeleton scripts, one per module.
 *
 * <p>Each case becomes a subtest named after its title, with its ID (kept as an {@code @id:} tag so re-documenting it
 * keeps the ID), requirements, priority and tags in the comment above; each precondition, step and expected result is
 * a comment plus a {@code warn "TODO …"} line, which runs (as a warning) until it is replaced with real commands, and
 * which {@code gatf docs} reads back as the step / check it stands for. The script ends with an {@code @call} per case.
 *
 * <p>Imported text is untrusted: it reaches a seleasy value only through {@link PickLocator#stepValue}, comments have
 * control characters removed, and subtest names keep a safe character set. Opt-in AI fill ({@code --ai}) asks the
 * project's AI provider for one statement per step; a reply is used only when {@link SelParser} reads it as a plain
 * browser step (navigation, an element action, a wait or an assertion), and it is then re-written from the parsed
 * parts through {@code PickLocator} — never pasted as written.
 */
public final class SelSkeleton {

    /** A skeleton's TODO line text starts with this; a check's then with {@link #CHECK}. */
    public static final String TODO = "TODO";
    public static final String CHECK = "check:";

    /** One manual case read from a sheet. */
    public static final class Case {
        public String id = "", title = "", module = "", tags = "", requirements = "", priority = "", description = "";
        public final List<String> preconditions = new ArrayList<String>();
        public final List<String> steps = new ArrayList<String>();
        public final List<String> expected = new ArrayList<String>();
    }

    /** The outcome: file name → script text, plus counts. */
    public static final class Result {
        public final Map<String, String> files = new LinkedHashMap<String, String>();
        public int cases, aiFilled, aiRejected, skippedValues;
        public final List<String> notes = new ArrayList<String>();
    }

    /** Most AI calls per conversion (each step is one call). */
    public static int maxAiCalls = 200;

    private SelSkeleton() {}

    // ---------------------------------------------------------------------------------------------- reading

    /** Rows of a sheet (header first) → cases. Columns by header name: the Test Cases sheet's, plus common synonyms. */
    public static List<Case> read(List<String[]> rows) {
        List<Case> out = new ArrayList<Case>();
        if (rows.isEmpty()) return out;
        String[] h = rows.get(0);
        int id = col(h, "test case id", "id", "case id", "key"), title = col(h, "title", "name", "summary", "test summary"),
                module = col(h, "module", "section", "folder", "component"), tags = col(h, "tags", "labels"),
                reqs = col(h, "requirements", "references", "coverage", "requirement"), prio = col(h, "priority"),
                desc = col(h, "description", "objective"), pre = col(h, "preconditions", "precondition"),
                steps = col(h, "test steps", "steps", "steps (step)", "action", "step action"),
                exp = col(h, "expected result", "expected results", "steps (expected result)", "result", "step expected");
        if (title < 0 && steps < 0) throw new IllegalArgumentException("no Title or Test Steps column in the first row");
        for (int r = 1; r < rows.size(); r++) {
            String[] row = rows.get(r);
            Case c = new Case();
            c.id = cell(row, id);
            c.title = cell(row, title);
            if (c.title.isEmpty() && c.id.isEmpty()) {
                // a continuation row (one step per row, as TestRail / Zephyr / Xray lay steps out): add to the previous case
                if (!out.isEmpty() && !cell(row, steps).isEmpty()) {
                    Case p = out.get(out.size() - 1);
                    p.steps.add(cell(row, steps).replaceAll("\\s*\\R\\s*", " "));
                    p.expected.add(cell(row, exp).replaceAll("\\s*\\R\\s*", " "));   // positional: may be empty
                }
                continue;
            }
            c.module = cell(row, module).replace('\\', '/').replace(" > ", "/").replaceAll("^/+|/+$", "");
            c.tags = cell(row, tags);
            c.requirements = cell(row, reqs);
            c.priority = cell(row, prio);
            c.description = cell(row, desc);
            c.preconditions.addAll(list(cell(row, pre)));
            c.steps.addAll(list(cell(row, steps)));
            c.expected.addAll(positional(cell(row, exp)));
            out.add(c);
        }
        return out;
    }

    private static int col(String[] h, String... names) {
        for (String n : names) {
            for (int i = 0; i < h.length; i++) if (h[i] != null && h[i].trim().toLowerCase(Locale.ROOT).equals(n)) return i;
        }
        return -1;
    }

    private static String cell(String[] row, int i) {
        return i < 0 || i >= row.length || row[i] == null ? "" : row[i].trim();
    }

    /** Like {@link #list}, but a numbered list keeps its empty items ("2. " = no check for step 2). */
    static List<String> positional(String cell) {
        List<String> out = new ArrayList<String>();
        boolean numbered = cell.trim().matches("(?s)\\d{1,3}[.)].*");
        for (String l : cell.split("\\R")) {
            String t = l.trim();
            if (numbered) {
                if (!t.matches("\\d{1,3}[.)](\\s.*)?")) { if (!out.isEmpty() && !t.isEmpty()) out.set(out.size() - 1, (out.get(out.size() - 1) + " " + t).trim()); continue; }
                out.add(t.replaceFirst("^\\d{1,3}[.)]", "").trim());
            } else if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    /** "1. a\n2. b" (the sheet's numbered lists) or plain lines → items. */
    static List<String> list(String cell) {
        List<String> out = new ArrayList<String>();
        for (String l : cell.split("\\R")) {
            String t = l.trim().replaceFirst("^\\d{1,3}[.)](\\s+|$)", "").trim();
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------- writing

    /**
     * @param ai opt-in: prompt → one-line reply (null = no AI); each step is asked once, {@link #maxAiCalls} in all
     */
    public static Result write(List<Case> cases, String sourceName, Function<String, String> ai) {
        Result res = new Result();
        Map<String, List<Case>> byModule = new LinkedHashMap<String, List<Case>>();
        for (Case c : cases) byModule.computeIfAbsent(c.module, k -> new ArrayList<Case>()).add(c);
        int[] calls = { 0 };
        for (Map.Entry<String, List<Case>> e : byModule.entrySet()) {
            String mod = e.getKey().replaceAll("[^A-Za-z0-9_./-]", "_").replaceAll("(^|/)\\.+(?=/|$)", "$1_").replaceAll("^/+", "");
            String file = (mod.isEmpty() ? "manual" : mod) + ".sel";
            StringBuilder b = new StringBuilder();
            b.append("// ").append(comment(e.getKey().isEmpty() ? "Manual test cases" : e.getKey())).append(" (seleasy skeleton from ")
                    .append(comment(sourceName)).append(")\n");
            b.append("// Each subtest is one manual test case: replace every warn \"TODO ...\" line with real commands.\n");
            b.append("open chrome\n");
            Set<String> names = new HashSet<String>();
            List<String> calls2 = new ArrayList<String>();
            for (Case c : e.getValue()) {
                String name = name(c, names);
                calls2.add(name);
                b.append('\n');
                StringBuilder tagLine = new StringBuilder();
                String id = safeId(c.id);
                if (!id.isEmpty()) {
                    if (!id.equals(c.id)) res.notes.add("ID \"" + comment(c.id) + "\" written as @id:" + id + " (IDs keep letters, digits, _ . -)");
                    tagLine.append("@id:").append(id).append(' ');
                }
                for (String r : c.requirements.split("[,;\\s]+")) if (r.matches("[A-Za-z][A-Za-z0-9_]*-\\d+")) tagLine.append('@').append(r).append(' ');
                if (c.priority.matches("(?i)p[0-4]")) tagLine.append('@').append(c.priority.toUpperCase(Locale.ROOT)).append(' ');
                for (String t : c.tags.split("[,;\\s]+")) {
                    String x = t.startsWith("@") ? t.substring(1) : t;
                    if (x.matches("[A-Za-z0-9_][A-Za-z0-9_.:-]*") && !x.startsWith("id:")) tagLine.append('@').append(x).append(' ');
                }
                if (tagLine.length() > 0) b.append("// ").append(tagLine.toString().trim()).append('\n');
                if (!c.description.isEmpty()) b.append("// ").append(comment(c.description)).append('\n');
                b.append("subtest \"").append(name).append("\"\n{\n");
                for (String p : c.preconditions) b.append("    // Precondition: ").append(comment(p)).append('\n');
                int n = 0;
                List<String> exp = new ArrayList<String>(c.expected);
                for (String s : c.steps) {
                    n++;
                    b.append("    // Step ").append(n).append(": ").append(comment(s)).append('\n');
                    String filled = ai == null || calls[0] >= maxAiCalls ? null : fill(ai, c, s, calls, res);
                    if (filled != null) {
                        b.append("    // (AI suggestion: review it)\n    ").append(filled).append('\n');
                        res.aiFilled++;
                    } else {
                        b.append("    ").append(todo(s, false, res)).append('\n');
                    }
                    // expected results are listed after the step with the same number (the sheet keeps them in order)
                    if (exp.size() > 0 && (c.steps.size() == c.expected.size() || n == c.steps.size())) {
                        int take = c.steps.size() == c.expected.size() ? 1 : exp.size();
                        for (int i = 0; i < take && !exp.isEmpty(); i++) {
                            String x = exp.remove(0).replaceFirst("^\\(step \\d+\\)\\s*", "");
                            if (x.isEmpty()) continue;
                            b.append("    // Expected: ").append(comment(x)).append('\n');
                            b.append("    ").append(todo(x, true, res)).append('\n');
                        }
                    }
                }
                for (String x : exp) {   // a case with checks but no steps
                    if (x.isEmpty()) continue;
                    b.append("    // Expected: ").append(comment(x)).append('\n');
                    b.append("    ").append(todo(x, true, res)).append('\n');
                }
                if (c.steps.isEmpty() && String.join("", c.expected).isEmpty()) b.append("    ").append(todo("write the steps", false, res)).append('\n');
                b.append("}\n");
                res.cases++;
            }
            b.append('\n');
            for (String n2 : calls2) b.append("@call \"").append(n2).append("\"\n");
            String unique = file;
            for (int i = 2; taken(res.files.keySet(), unique); i++) unique = file.replaceAll("\\.sel$", "") + "-" + i + ".sel";
            res.files.put(unique, b.toString());
        }
        return res;
    }

    /** An ID usable in an {@code @id:} tag: other characters become {@code _}; "" when nothing is left. */
    static String safeId(String id) {
        String s = id == null ? "" : id.trim().replaceAll("[^A-Za-z0-9_.-]", "_").replaceAll("^[_.-]+", "");
        return s.length() > 64 ? s.substring(0, 64) : s;
    }

    /** Names that differ only in case collide on Windows / macOS file systems. */
    private static boolean taken(Set<String> names, String n) {
        for (String x : names) if (x.equalsIgnoreCase(n)) return true;
        return false;
    }

    /** A {@code warn "TODO …"} line; text the value rules refuse becomes a bare TODO (the comment above keeps it). */
    static String todo(String text, boolean check, Result res) {
        String v = PickLocator.stepValue(TODO + " " + (check ? CHECK + " " : "") + text);
        if (v == null) {
            res.skippedValues++;
            v = TODO + (check ? " " + CHECK : "") + " (see the comment above)";
        }
        return "warn \"" + v + "\"";
    }

    /** A {@link PickLocator#stepValue} result read back as the text it carries. */
    static String unvalue(String v) {
        String s = v.replace("\\\"", "\"").replace("\\\\", "\\");
        return s.startsWith("#[[") && s.endsWith("]]#") ? s.substring(3, s.length() - 3) : s;
    }

    /** One comment line: no control / line-separator characters. */
    static String comment(String s) {
        return s == null ? "" : s.replaceAll("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]", " ").trim();
    }

    /** A unique, safe subtest name from the title (else the ID). */
    static String name(Case c, Set<String> taken) {
        String n = c.title.replaceAll("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029\"'\\\\$#@\\[\\]{}()`]", " ").replaceAll("\\s+", " ").trim();
        if (n.length() > 100) n = n.substring(0, 100).trim();
        if (n.isEmpty()) n = c.id.replaceAll("[^A-Za-z0-9_.-]", "");
        if (n.isEmpty()) n = "case";
        // a name that is the start of a statement keyword is refused by Command ("cannot begin with a reserved keyword")
        String lower = n.toLowerCase(Locale.ROOT);
        for (String k : StepText.get().templates().keySet()) {
            if (k.toLowerCase(Locale.ROOT).startsWith(lower) || lower.equals(k.toLowerCase(Locale.ROOT))) { n = "case " + n; break; }
        }
        String u = n;
        for (int i = 2; !taken.add(u.toLowerCase(Locale.ROOT)); i++) u = n + " " + i;
        return u;
    }

    // ---------------------------------------------------------------------------------------------- AI fill

    static final String SYSTEM = "You turn one manual UI test step into exactly one seleasy statement (GATF's browser test language). "
            + "Use only: goto <url> | click <loc> | type \"<text>\" <loc> | select text@\"<option>\" <loc> | hover <loc> | clear <loc> | "
            + "back | forward | refresh | ?? <loc> (element present) | ?? <loc> text =\"<text>\" (assert). "
            + "A locator <loc> is by@\"value\" with by one of id, name, css, xpath, text, role, label, placeholder, testid. "
            + "Reply with the statement only, on one line, or NONE when the step cannot be written that way.";

    public static String systemPrompt() {
        return SYSTEM;
    }

    /** One AI suggestion, gated; null = keep the TODO. */
    static String fill(Function<String, String> ai, Case c, String step, int[] calls, Result res) {
        calls[0]++;
        String reply;
        try {
            reply = ai.apply("Test case: " + comment(c.title) + "\nStep: " + comment(step));
        } catch (RuntimeException e) {
            res.notes.add("AI call failed: " + e.getClass().getSimpleName());
            return null;
        }
        String safe = gate(reply);
        if (safe == null && reply != null && !reply.trim().equalsIgnoreCase("NONE")) res.aiRejected++;
        return safe;
    }

    /**
     * An AI reply → a safe statement, or null. Parsed with SelParser; only a navigation, a simple element action, a
     * wait or an assertion with a plain locator is accepted, and it is re-written from its parsed parts.
     */
    static String gate(String reply) {
        if (reply == null) return null;
        String line = reply.trim();
        if (line.startsWith("```")) line = line.replaceAll("^```[a-z]*\\s*|\\s*```$", "").trim();
        if (line.isEmpty() || line.contains("\n") || line.contains("\r") || line.equalsIgnoreCase("NONE")) return null;
        SelScript sc = new SelParser().parse("ai.sel", line);
        if (sc.steps.size() != 1) return null;
        Step s = sc.steps.get(0);
        if (s.hasBlock || s.reason != null || s.trailingComment != null || s.noWait) return null;
        switch (s.kind) {
            case GOTO: {
                String u = PickLocator.gotoUrl(s.text);
                return u == null ? null : "goto " + u;
            }
            case BACK: return "back";
            case FORWARD: return "forward";
            case REFRESH: return "refresh";
            case ACTION: {
                String loc = loc(s.target);
                if (loc == null || s.target2 != null || "true".equals(s.args.get("waited"))) return null;
                switch (s.verb == null ? "" : s.verb) {
                    case "click": return s.qualifier.isEmpty() ? "click " + loc : null;
                    case "hover": return "hover " + loc;
                    case "clear": return "clear " + loc;
                    case "type": {
                        if (!s.qualifier.isEmpty() || !"type".equalsIgnoreCase(s.keyword)) return null;
                        String v = PickLocator.stepValue(s.text);
                        return v == null ? null : "type \"" + v + "\" " + loc;
                    }
                    case "select": {
                        if (!"text".equals(s.args.get("mode"))) return null;
                        String v = PickLocator.stepValue(s.text);
                        return v == null ? null : "select text@\"" + v + "\" " + loc;
                    }
                    default: return null;
                }
            }
            case WAIT: {
                String loc = loc(s.target);
                return loc == null || !"present".equals(s.verb) || !"??".equals(s.keyword) || s.timeoutSec != null ? null : "?? " + loc;
            }
            case ASSERT: {
                String loc = loc(s.target);
                if (loc == null || s.assertion == null || !"??".equals(s.keyword) || s.timeoutSec != null) return null;
                if (!"text".equals(s.assertion.property) || !"=".equals(s.assertion.op) || s.assertion.value == null) return null;
                String v = PickLocator.stepValue(s.assertion.value);
                return v == null ? null : "?? " + loc + " text =\"" + v + "\"";
            }
            default:
                return null;
        }
    }

    private static final Set<String> BY = new HashSet<String>(java.util.Arrays.asList("id", "name", "css", "xpath", "text", "role", "label",
            "placeholder", "testid"));

    /** A plain locator re-written as {@code by@"value"}, or null. */
    private static String loc(SelScript.Locator l) {
        if (l == null || l.unsupported != null || l.by == null) return null;
        String by = l.by.toLowerCase(Locale.ROOT);
        if (!BY.contains(by)) return null;
        // a quote or backslash inside a locator does not survive re-quoting (an xpath literal turns invalid): refuse
        if (l.value == null || l.value.indexOf('"') >= 0 || l.value.indexOf('\\') >= 0) return null;
        String v = PickLocator.stepValue(l.value);
        if (v == null || v.isEmpty()) return null;
        return by + "@\"" + v + "\"";
    }

    /** True when {@code k} is a statement kind the AI may fill (for docs and tests). */
    static boolean allowed(Kind k) {
        return k == Kind.GOTO || k == Kind.BACK || k == Kind.FORWARD || k == Kind.REFRESH || k == Kind.ACTION || k == Kind.WAIT || k == Kind.ASSERT;
    }
}
