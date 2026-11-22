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
package com.gatf.imports;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gatf.imports.JsLite.T;
import com.gatf.imports.JsLite.Tok;
import com.gatf.record.PickLocator;
import com.gatf.selenium.LocatorRanking;

/**
 * Best-effort importer: Playwright test specs (.spec.ts / .spec.js) → a seleasy suite.
 *
 * <p>Δ189: the spec is read with a small JavaScript lexer ({@link JsLite}) instead of line regexes, so statements
 * that span lines, chained locators ({@code .first()}, {@code .filter()}), escaped quotes and template literals are
 * handled, and every warning carries the statement's own line. Each {@code test()} becomes a {@code subtest} plus an
 * {@code @call} (a seleasy subtest runs only when called), {@code test.only/skip/fixme} become subtest markers, and
 * {@code test.beforeEach/afterEach/beforeAll/afterAll} become seleasy hooks. Locator variables, page objects (classes in
 * the same file: fields, constructor and getter locators, methods inlined with their literal arguments) and fixtures
 * from {@code test.extend} (a page object, or setup/teardown statements around {@code use()}) are resolved.
 * {@code getByRole/Text/Label/Placeholder/TestId/AltText/Title} map to seleasy semantic locators. Spec files written by
 * GATF's own Playwright exporter import back to the same steps (subtests from {@code test.step}, hooks, {@code @call}s).
 * A relative {@code goto} becomes {@code goto ${baseUrl}/…}; {@code ${baseUrl}} is the only variable reference the
 * importer writes, and it never turns template text from the spec into one (Δ163a).
 *
 * <p>Constructs it cannot translate are written as {@code // UNSUPPORTED: …} comments and reported with their line.
 * Imported text reaches a step only through {@link PickLocator#stepValue}, {@link PickLocator#gotoUrl} and
 * {@link LocatorRanking#unsafe} (Δ163a); seleasy {@code sleep} is in milliseconds.
 */
public class PlaywrightImporter {

    /** A value an expression evaluates to. */
    private static final class Val {
        enum K { PAGE, LOC, STR, OBJ, FN, OTHER }

        final K k;
        String loc;                 // LOC: the seleasy locator
        boolean approx;             // LOC: approximated (reported)
        List<String> parts;         // STR: literal parts, or BASE for ${baseUrl}
        ClassDef cls;               // OBJ
        Ctx self;                   // OBJ: the instance's field scope
        FnDef fn;                   // FN

        Val(K k) {
            this.k = k;
        }

        static Val str(String s) {
            Val v = new Val(K.STR);
            v.parts = new ArrayList<String>();
            v.parts.add(s);
            return v;
        }

        static Val loc(String l, boolean approx) {
            Val v = new Val(K.LOC);
            v.loc = l;
            v.approx = approx;
            return v;
        }

        boolean literal() {
            return k == K.STR && !parts.contains(BASE) && !parts.contains(ENV);
        }

        String text() {
            return String.join("", parts);
        }
    }

    private static final String BASE = "\u0000baseUrl\u0000";
    /** An environment variable other than the base URL: never written as a reference (only a typed password maps back). */
    private static final String ENV = "\u0000env\u0000";
    private static final Val PAGE = new Val(Val.K.PAGE);

    private static final class FnDef {
        String name;
        List<String> params = new ArrayList<String>();
        int from, to;               // body tokens (inside the braces), or an expression body
        boolean exprBody;
        Ctx closure;
    }

    private static final class ClassDef {
        String name, parent;
        final Map<String, int[]> fields = new LinkedHashMap<String, int[]>();     // name → initializer expression
        final Map<String, FnDef> methods = new LinkedHashMap<String, FnDef>();
        final Map<String, FnDef> getters = new LinkedHashMap<String, FnDef>();
        FnDef ctor;
    }

    private static final class Fixture {
        String name;
        FnDef fn;                   // async ({ page }, use) => { setup; await use(x); teardown }
        Val option;                 // an option fixture's default value
    }

    /** A scope: variable bindings, and (for an object) the instance's fields. */
    private static final class Ctx {
        final Ctx parent;
        final Map<String, Val> vars = new HashMap<String, Val>();
        ClassDef cls;               // non-null: 'this' is an instance of cls
        Ctx(Ctx parent) {
            this.parent = parent;
        }

        Val get(String n) {
            for (Ctx c = this; c != null; c = c.parent) if (c.vars.containsKey(n)) return c.vars.get(n);
            return null;
        }

        Ctx self() {
            for (Ctx c = this; c != null; c = c.parent) if (c.cls != null) return c;
            return null;
        }
    }

    /** A subtest or hook being written. */
    private static final class Def {
        String name, marker;
        final StringBuilder body = new StringBuilder();
    }

    private List<Tok> t;
    private ImportResult res;
    private final Map<String, ClassDef> classes = new LinkedHashMap<String, ClassDef>();
    private final Map<String, FnDef> functions = new LinkedHashMap<String, FnDef>();
    private final Map<String, Fixture> fixtures = new LinkedHashMap<String, Fixture>();
    private final Set<String> testNames = new HashSet<String>();
    private final Map<String, String> envBase = new HashMap<String, String>();   // env name → baseUrl (exporter header)
    private final Set<String> importedNames = new HashSet<String>();
    private final Map<String, Def> hooks = new LinkedHashMap<String, Def>();
    private final List<Def> subtests = new ArrayList<Def>();
    private final StringBuilder main = new StringBuilder();
    private final Set<String> testIdents = new HashSet<String>(Set.of("test"));
    private int unit, actions, tests, depth;
    private final List<String> describe = new ArrayList<String>();

    /** Δ240e: {@code --filter}: only tests whose title (describe titles joined by {@code " / "}) it finds a match in. */
    private final Pattern filter;
    private int filtered;

    public PlaywrightImporter() {
        this(null);
    }

    /** Δ240e: @param filter optional regex on the test title; null or blank = every test */
    public PlaywrightImporter(String filter) {
        this.filter = Importers.filterPattern(filter);
    }

    public ImportResult importSource(String src, String suiteName) {
        res = new ImportResult();
        res.type = "playwright";
        res.kind = "sel";
        res.fileName = safeName(suiteName) + ".sel";
        res.unit("statement");
        if (src == null) src = "";
        exporterEnv(src);
        t = JsLite.lex(src);

        // pass 1: declarations (imports, classes, functions, fixtures) anywhere at the top level
        List<int[]> top = JsLite.statements(t, 0, t.size());
        for (int[] s : top) declare(s[0], s[1]);
        // pass 2: tests, hooks, describes
        Ctx root = new Ctx(null);
        int before = tests;
        for (int[] s : top) topLevel(s[0], s[1], root);
        if (filtered > 0 && tests == before) {   // Δ240e: every test was filtered out (not a file without test() wrappers)
            throw new ImportException("nothing to import: --filter matched none of the " + filtered + " test(s)");
        }
        if (tests == before && hooks.isEmpty() && subtests.isEmpty()) {
            // no test() wrapper — translate the whole file as one subtest
            Def d = new Def();
            d.name = name(suiteName == null || suiteName.isBlank() ? "imported" : suiteName);
            if (filter != null && !filter.matcher(d.name).find()) {   // Δ240e: the whole file is one test, titled by the suite name
                throw new ImportException("nothing to import: --filter matched none of the 1 test(s) (a file without test() is one test named " + d.name + ")");
            }
            Ctx c = new Ctx(root);
            c.vars.put("page", PAGE);
            for (int[] s : top) if (!isDeclaration(s[0])) statement(s[0], s[1], c, d.body, "  ");
            if (d.body.length() > 0) { subtests.add(d); main.append("@call \"").append(d.name).append("\"\n"); tests++; }
        }

        StringBuilder out = new StringBuilder();
        out.append("// Imported from Playwright by GATF — best-effort; review selectors and assertions.\n");
        out.append("open chrome\n").append("maximize\n\n");
        for (String k : List.of("beforeAll", "beforeEach", "afterEach", "afterAll")) {
            Def h = hooks.get(k);
            if (h != null && h.body.length() > 0) out.append(k).append("\n{\n").append(h.body).append("}\n\n");
        }
        for (Def d : subtests) {
            out.append(d.marker == null ? "" : d.marker + " ").append("subtest \"").append(d.name).append("\"\n{\n").append(d.body).append("}\n\n");
        }
        out.append(main);
        res.content = out.toString();
        res.stat("tests", tests);
        res.stat("actions", actions);
        res.stat("hooks", hooks.size());
        res.stat("unsupported", res.unsupported.size());
        if (filtered > 0) res.stat("filtered", filtered);   // Δ240e
        return res;
    }

    // ------------------------------------------------------------------ pass 1: declarations

    private static final Pattern EXPORT_ENV = Pattern.compile("\\$\\{([A-Za-z_][A-Za-z0-9_]*)\\}\\s*->\\s*([A-Za-z_][A-Za-z0-9_]*)");

    /** GATF's exporter lists "${baseUrl} -> GATF_BASEURL" in its header: that env variable is seleasy's baseUrl. */
    private void exporterEnv(String src) {
        for (String line : src.split("\n", 30)) {
            if (!line.startsWith("// Environment variables (names only):")) continue;
            Matcher m = EXPORT_ENV.matcher(line);
            while (m.find()) if (m.group(1).equals("baseUrl")) envBase.put(m.group(2), "baseUrl");
        }
        for (String n : List.of("BASE_URL", "BASEURL", "PLAYWRIGHT_BASE_URL", "GATF_BASEURL")) envBase.putIfAbsent(n, "baseUrl");
    }

    private boolean isDeclaration(int from) {
        Tok f = t.get(from);
        return f.is("import") || f.is("class") || f.is("function") || f.is("export") || f.is("interface") || f.is("type")
                || f.is("async") && from + 1 < t.size() && t.get(from + 1).is("function");
    }

    private void declare(int from, int to) {
        int i = from;
        if (t.get(i).is("export")) {
            i++;
            if (i < to && t.get(i).is("default")) i++;
        }
        if (i >= to) return;
        Tok f = t.get(i);
        if (f.is("import")) {
            // import { A, B as C } from './pages/x' — names that come from other files
            String from0 = null;
            for (int k = i; k < to; k++) if (t.get(k).is("from") && k + 1 < to && t.get(k + 1).isString()) from0 = t.get(k + 1).text;
            if (from0 != null && !from0.startsWith("@playwright/")) {
                for (int k = i + 1; k < to && !t.get(k).is("from"); k++) {
                    if (t.get(k).type == T.IDENT && !t.get(k).is("as") && !t.get(k).is("type")) importedNames.add(t.get(k).text);
                }
            }
            return;
        }
        if (f.is("class") && i + 1 < to && t.get(i + 1).type == T.IDENT) {
            ClassDef c = classDef(i, to);
            if (c != null) classes.put(c.name, c);
            return;
        }
        boolean async = f.is("async");
        if ((f.is("function") || async && i + 1 < to && t.get(i + 1).is("function"))) {
            int k = async ? i + 2 : i + 1;
            if (k < to && t.get(k).is("*")) k++;
            if (k < to && t.get(k).type == T.IDENT) {
                FnDef fn = fnFrom(k + 1, to);
                if (fn != null) { fn.name = t.get(k).text; functions.put(fn.name, fn); }
            }
            return;
        }
        if ((f.is("const") || f.is("let") || f.is("var")) && i + 2 < to && t.get(i + 1).type == T.IDENT) {
            String name = t.get(i + 1).text;
            int eq = indexOf(i + 2, to, "=");
            if (eq < 0) return;
            // const test = base.extend({...}) / test.extend<…>({...})
            int ext = -1;
            for (int k = eq + 1; k < to - 1; k++) if (t.get(k).is(".") && t.get(k + 1).is("extend")) { ext = k + 1; break; }
            if (ext > 0) {
                testIdents.add(name);
                int open = indexOf(ext, to, "(");
                if (open > 0) fixtures(open + 1, JsLite.close(t, open, to));
                return;
            }
            FnDef fn = arrow(eq + 1, to);
            if (fn != null) { fn.name = name; functions.put(name, fn); }
        }
    }

    private int indexOf(int from, int to, String p) {
        int depth = 0;
        for (int k = from; k < to; k++) {
            Tok x = t.get(k);
            if (depth == 0 && x.is(p)) return k;
            if (x.type == T.PUNCT && (x.text.equals("(") || x.text.equals("[") || x.text.equals("{"))) depth++;
            else if (x.type == T.PUNCT && (x.text.equals(")") || x.text.equals("]") || x.text.equals("}"))) depth--;
        }
        return -1;
    }

    /** {@code (params) { body }} or {@code (params): T { body }} starting at the '(' → FnDef. */
    private FnDef fnFrom(int open, int to) {
        if (open >= to || !t.get(open).is("(")) return null;
        int close = JsLite.close(t, open, to);
        FnDef fn = new FnDef();
        params(open + 1, close, fn.params);
        int brace = indexOf(close + 1, to, "{");
        if (brace < 0) return null;
        fn.from = brace + 1;
        fn.to = JsLite.close(t, brace, to);
        return fn;
    }

    /** {@code async (a, b) => { … }}, {@code async a => expr}, {@code async function (…) {…}} → FnDef, else null. */
    private FnDef arrow(int from, int to) {
        int i = from;
        if (i < to && t.get(i).is("async")) i++;
        if (i < to && t.get(i).is("function")) {
            i++;
            if (i < to && t.get(i).type == T.IDENT) i++;
            return fnFrom(i, to);
        }
        FnDef fn = new FnDef();
        int arrow;
        if (i < to && t.get(i).is("(")) {
            int close = JsLite.close(t, i, to);
            params(i + 1, close, fn.params);
            arrow = close + 1;
            if (arrow < to && t.get(arrow).is(":")) arrow = indexOf(arrow, to, "=>");   // return type
        } else if (i < to && t.get(i).type == T.IDENT) {
            fn.params.add(t.get(i).text);
            arrow = i + 1;
        } else {
            return null;
        }
        if (arrow < 0 || arrow >= to || !t.get(arrow).is("=>")) return null;
        if (arrow + 1 < to && t.get(arrow + 1).is("{")) {
            fn.from = arrow + 2;
            fn.to = JsLite.close(t, arrow + 1, to);
        } else {
            fn.exprBody = true;
            fn.from = arrow + 1;
            fn.to = to;
        }
        return fn;
    }

    /** Parameter names: plain names, defaults and types dropped; a destructured {a, b} parameter adds "{a,b}". */
    private void params(int from, int to, List<String> out) {
        for (int[] a : JsLite.args(t, from, to)) {
            Tok f = t.get(a[0]);
            if (f.is("{")) {
                StringBuilder b = new StringBuilder("{");
                int close = JsLite.close(t, a[0], a[1]);
                for (int[] p : JsLite.args(t, a[0] + 1, close)) {
                    if (t.get(p[0]).type == T.IDENT) b.append(b.length() > 1 ? "," : "").append(t.get(p[0]).text);
                }
                out.add(b.append("}").toString());
            } else if (f.type == T.IDENT) {
                int k = a[0];
                while (k < a[1] && (t.get(k).is("readonly") || t.get(k).is("private") || t.get(k).is("public") || t.get(k).is("protected"))) k++;
                out.add(k < a[1] ? t.get(k).text : f.text);
            } else {
                out.add("?");
            }
        }
    }

    private ClassDef classDef(int at, int to) {
        ClassDef c = new ClassDef();
        c.name = t.get(at + 1).text;
        int k = at + 2;
        if (k < to && t.get(k).is("extends") && k + 1 < to) c.parent = t.get(k + 1).text;
        int brace = indexOf(at, to, "{");
        if (brace < 0) return null;
        int end = JsLite.close(t, brace, to);
        // Δ189 (verifier): members are scanned, not split on line breaks, so a one-line class body parses too
        int i = brace + 1;
        while (i < end) {
            if (t.get(i).is(";")) { i++; continue; }
            int start = i;
            while (i < end && (t.get(i).is("readonly") || t.get(i).is("private") || t.get(i).is("public") || t.get(i).is("protected")
                    || t.get(i).is("static") || t.get(i).is("async") || t.get(i).is("override") || t.get(i).is("get") && i + 1 < end && t.get(i + 1).type == T.IDENT)) i++;
            if (i < end && t.get(i).type == T.IDENT && i + 1 < end && t.get(i + 1).is("(")) {
                int close = JsLite.close(t, i + 1, end);
                int body = close + 1;
                while (body < end && !t.get(body).is("{")) body++;
                int stop = body < end ? JsLite.close(t, body, end) + 1 : end;
                member(c, start, Math.min(stop, end));
                i = stop;
                continue;
            }
            // a field: up to ';' or the line break before the next member
            int depth = 0, f = i;
            for (; f < end; f++) {
                Tok x = t.get(f);
                if (x.is("(") || x.is("[") || x.is("{")) depth++;
                else if (x.is(")") || x.is("]") || x.is("}")) depth--;
                else if (depth == 0 && x.is(";")) break;
                if (depth == 0 && f + 1 < end && t.get(f + 1).line > x.line && !x.is("=") && !x.is(".") && !t.get(f + 1).is(".")) { f++; break; }
            }
            if (f > start) member(c, start, f);
            i = Math.max(f, start + 1);
        }
        return c;
    }

    private void member(ClassDef c, int from, int to) {
        int i = from;
        while (i < to && (t.get(i).is("readonly") || t.get(i).is("private") || t.get(i).is("public") || t.get(i).is("protected")
                || t.get(i).is("static") || t.get(i).is("async") || t.get(i).is("override"))) i++;
        if (i >= to || t.get(i).type != T.IDENT) return;
        boolean getter = t.get(i).is("get") && i + 1 < to && t.get(i + 1).type == T.IDENT;
        if (getter) i++;
        String name = t.get(i).text;
        if (i + 1 < to && t.get(i + 1).is("(")) {
            FnDef fn = fnFrom(i + 1, to);
            if (fn == null) return;
            fn.name = name;
            if (name.equals("constructor")) c.ctor = fn;
            else if (getter) c.getters.put(name, fn);
            else c.methods.put(name, fn);
            return;
        }
        int eq = indexOf(i + 1, to, "=");
        if (eq < 0) return;                               // a declaration without an initializer
        FnDef fn = arrow(eq + 1, to);
        if (fn != null) { fn.name = name; c.methods.put(name, fn); return; }
        c.fields.put(name, new int[] { eq + 1, to });
    }

    /** test.extend({ name: async ({ page }, use) => { … }, opt: ['x', { option: true }] }). */
    private void fixtures(int from, int to) {
        if (from >= to || !t.get(from).is("{")) return;
        int end = JsLite.close(t, from, to);
        for (int[] e : JsLite.args(t, from + 1, end)) {
            if (t.get(e[0]).type != T.IDENT && !t.get(e[0]).isString()) continue;
            int colon = indexOf(e[0], e[1], ":");
            if (colon < 0) continue;
            Fixture fx = new Fixture();
            fx.name = t.get(e[0]).text;
            int v = colon + 1;
            if (v < e[1] && t.get(v).is("[")) {
                int close = JsLite.close(t, v, e[1]);
                List<int[]> items = JsLite.args(t, v + 1, close);
                if (!items.isEmpty()) {
                    fx.fn = arrow(items.get(0)[0], items.get(0)[1]);
                    if (fx.fn == null) fx.option = literal(items.get(0)[0], items.get(0)[1]);
                }
            } else {
                fx.fn = arrow(v, e[1]);
                if (fx.fn == null) fx.option = literal(v, e[1]);
            }
            fixtures.put(fx.name, fx);
        }
    }

    private Val literal(int from, int to) {
        if (to - from == 1 && t.get(from).isString()) return Val.str(t.get(from).text);
        if (to - from == 1 && t.get(from).type == T.NUMBER) return Val.str(t.get(from).text);
        return null;
    }

    // ------------------------------------------------------------------ pass 2: tests, hooks, describes

    private void topLevel(int from, int to, Ctx root) {
        if (isDeclaration(from)) return;
        Tok f = t.get(from);
        if (f.is("const") || f.is("let") || f.is("var")) {
            // a top-level constant: const USER = 'x' / const url = '/login'
            if (from + 3 < to && t.get(from + 1).type == T.IDENT && t.get(from + 2).is("=")) {
                Val v = eval(from + 3, to, root, false);
                if (v != null && (v.k == Val.K.STR || v.k == Val.K.LOC)) root.vars.put(t.get(from + 1).text, v);
            }
            return;
        }
        if (f.type != T.IDENT || !testIdents.contains(f.text)) {
            if (!f.is("expect") && !(f.type == T.PUNCT)) {
                res.warn("line " + f.line, trunc(JsLite.text(t, from, to)), "not a test, hook or declaration — ignored");
            }
            return;
        }
        // test(...) / test.only / test.skip / test.fixme / test.describe(...) / test.beforeEach(...) / test.use(...)
        int i = from + 1;
        List<String> path = new ArrayList<String>();
        while (i + 1 < to && t.get(i).is(".") && t.get(i + 1).type == T.IDENT) { path.add(t.get(i + 1).text); i += 2; }
        if (i >= to || !t.get(i).is("(")) return;
        int close = JsLite.close(t, i, to);
        List<int[]> args = JsLite.args(t, i + 1, close);
        String head = path.isEmpty() ? "" : path.get(0);
        if (head.equals("describe")) {
            if (path.size() > 1 && path.get(1).equals("configure")) return;
            String title = args.isEmpty() || !t.get(args.get(0)[0]).isString() ? "" : t.get(args.get(0)[0]).text;
            FnDef body = args.isEmpty() ? null : arrow(args.get(args.size() - 1)[0], args.get(args.size() - 1)[1]);
            if (body == null || body.exprBody) return;
            if (path.contains("skip") || path.contains("fixme") || path.contains("only")) {
                res.warn("line " + f.line, "test.describe." + String.join(".", path.subList(1, path.size())) + "('" + title + "')",
                        "a describe-level marker is not carried over: mark its subtests instead");
            }
            if (!title.isEmpty()) describe.add(title);
            for (int[] s : JsLite.statements(t, body.from, body.to)) {
                if (!isDeclaration(s[0])) topLevel(s[0], s[1], root);
                else declare(s[0], s[1]);
            }
            if (!title.isEmpty()) describe.remove(describe.size() - 1);
            return;
        }
        if (head.equals("beforeEach") || head.equals("afterEach") || head.equals("beforeAll") || head.equals("afterAll")) {
            FnDef fn = args.isEmpty() ? null : arrow(args.get(args.size() - 1)[0], args.get(args.size() - 1)[1]);
            if (fn == null) return;
            if (!describe.isEmpty()) {
                res.warn("line " + f.line, "test." + head + " in describe '" + describe.get(describe.size() - 1) + "'",
                        "seleasy hooks are per script: it runs around every subtest of the file");
            }
            Def h = hooks.computeIfAbsent(head, k -> new Def());
            h.name = head;
            body(fn, root, h.body, "  ", f.line);
            return;
        }
        if (head.equals("use")) {
            baseFromUse(args, f.line);
            return;
        }
        if (head.equals("step") || head.equals("info") || head.equals("setTimeout") || head.equals("slow")) return;
        // a test: test('name', async ({ page }) => { … }) with an optional details object
        if (args.size() < 2 || !t.get(args.get(0)[0]).isString() && t.get(args.get(0)[0]).type != T.TEMPLATE) {
            if (head.equals("skip") || head.equals("fixme") || head.equals("only")) {
                res.warn("line " + f.line, "test." + head + "(" + trunc(JsLite.text(t, i + 1, close)) + ")", "a conditional skip is not carried over");
            }
            return;
        }
        FnDef fn = arrow(args.get(args.size() - 1)[0], args.get(args.size() - 1)[1]);
        String title = t.get(args.get(0)[0]).text;
        List<String> full = new ArrayList<String>(describe);
        full.add(title);
        if (filter != null && !filter.matcher(String.join(" / ", full)).find()) { filtered++; return; }   // Δ240e
        tests++;
        Def d = new Def();
        d.name = name(String.join(" / ", full));
        if (head.equals("only") || head.equals("skip") || head.equals("fixme")) d.marker = head;
        if (fn == null || fn.exprBody) {
            int u = res.source();
            res.skipped(u, "line " + f.line, "test '" + title + "'", "its body is not a function — skipped");
            return;
        }
        StringBuilder top = new StringBuilder();
        boolean exporterShaped = body(fn, root, d.body, "  ", f.line, top);
        if (exporterShaped) {
            main.append(top);                 // GATF's exporter wrote this test: its main body is the script's own
        } else {
            subtests.add(d);
            main.append("@call \"").append(d.name).append("\"\n");
        }
    }

    /** test.use({ baseURL: 'https://…' }) → the baseUrl variable for gatf-config. */
    private void baseFromUse(List<int[]> args, int line) {
        if (args.isEmpty() || !t.get(args.get(0)[0]).is("{")) return;
        int open = args.get(0)[0];
        int close = JsLite.close(t, open, args.get(0)[1]);
        for (int[] e : JsLite.args(t, open + 1, close)) {
            String key = t.get(e[0]).text;
            int colon = indexOf(e[0], e[1], ":");
            if (key.equals("baseURL") && colon > 0 && colon + 2 == e[1] && t.get(colon + 1).isString()) {
                if (res.variables == null) res.variables = new LinkedHashMap<String, Object>();
                res.variables.put("baseUrl", t.get(colon + 1).text);
            } else {
                res.warn("line " + line, "test.use({ " + key + " })", "project/browser options are not carried over: set them in gatf-config");
            }
        }
    }

    /**
     * Translates a test or hook function: binds its fixture parameters (setup statements before {@code use()} run
     * first, teardown after), then its statements. Returns true when the body is in the GATF exporter's shape (step
     * functions defined inside one test): then its other statements go to {@code top} (no indent) instead.
     */
    private boolean body(FnDef fn, Ctx root, StringBuilder out, String ind, int line) {
        return body(fn, root, out, ind, line, null);
    }

    private boolean body(FnDef fn, Ctx root, StringBuilder out, String ind, int line, StringBuilder top) {
        Ctx c = new Ctx(root);
        c.vars.put("page", PAGE);
        List<Fixture> teardown = new ArrayList<Fixture>();
        if (!fn.params.isEmpty() && fn.params.get(0).startsWith("{")) {
            for (String p : fn.params.get(0).substring(1, fn.params.get(0).length() - 1).split(",")) {
                if (p.isEmpty() || p.equals("page")) continue;
                Fixture fx = fixtures.get(p);
                if (fx == null) {
                    if (!p.equals("browserName") && !p.equals("baseURL")) {
                        int u = res.source();
                        res.partial(u, "line " + line, "fixture '" + p + "'", p.equals("context") || p.equals("browser") || p.equals("request")
                                ? "Playwright's " + p + " fixture has no seleasy equivalent; steps using it are reported"
                                : "not defined in this file (test.extend) — define it here or inline its steps");
                    }
                    continue;
                }
                if (fx.option != null) { c.vars.put(p, fx.option); continue; }
                c.vars.put(p, fixture(fx, root, out, ind));
                teardown.add(0, fx);
            }
        }
        boolean shaped = false;
        if (top != null) shaped = exporterShaped(fn);
        for (int[] s : JsLite.statements(t, fn.from, fn.to)) {
            if (shaped && stepDef(s[0], s[1], c)) continue;
            statement(s[0], s[1], c, shaped ? top : out, shaped ? "" : ind);
        }
        for (Fixture fx : teardown) fixtureTeardown(fx, root, out, ind);
        return shaped;
    }

    /** Runs a fixture's setup (statements before {@code await use(x)}) and returns what it hands to the test. */
    private Val fixture(Fixture fx, Ctx root, StringBuilder out, String ind) {
        if (fx.fn == null || fx.fn.exprBody) return new Val(Val.K.OTHER);
        Ctx c = new Ctx(root);
        c.vars.put("page", PAGE);
        String use = fx.fn.params.size() > 1 ? fx.fn.params.get(1) : "use";
        Val handed = new Val(Val.K.OTHER);
        for (int[] s : JsLite.statements(t, fx.fn.from, fx.fn.to)) {
            int u = useCall(s[0], s[1], use);
            if (u >= 0) {
                int close = JsLite.close(t, u, s[1]);
                Val v = eval(u + 1, close, c, false);
                if (v != null) handed = v;
                break;
            }
            statement(s[0], s[1], c, out, ind);
        }
        return handed;
    }

    private void fixtureTeardown(Fixture fx, Ctx root, StringBuilder out, String ind) {
        if (fx.fn == null || fx.fn.exprBody) return;
        Ctx c = new Ctx(root);
        c.vars.put("page", PAGE);
        String use = fx.fn.params.size() > 1 ? fx.fn.params.get(1) : "use";
        boolean after = false;
        for (int[] s : JsLite.statements(t, fx.fn.from, fx.fn.to)) {
            if (after) statement(s[0], s[1], c, out, ind);
            else if (useCall(s[0], s[1], use) >= 0) after = true;
        }
    }

    /** Index of the '(' of {@code await use(…)} in the statement, or -1. */
    private int useCall(int from, int to, String use) {
        int i = from;
        if (i < to && t.get(i).is("await")) i++;
        return i + 1 < to && t.get(i).is(use) && t.get(i + 1).is("(") ? i + 1 : -1;
    }

    /** GATF exporter shape: the test defines {@code const st_x = async () => { await test.step('x', …) }} functions. */
    private boolean exporterShaped(FnDef fn) {
        for (int[] s : JsLite.statements(t, fn.from, fn.to)) if (stepDefName(s[0], s[1]) != null) return true;
        return false;
    }

    /** For {@code const f = async () => { await test.step('name', async () => {…}) }}: {f, name, marker}; else null. */
    private String[] stepDefName(int from, int to) {
        if (!(t.get(from).is("const") || t.get(from).is("let")) || from + 2 >= to || t.get(from + 1).type != T.IDENT) return null;
        int eq = indexOf(from + 2, to, "=");
        FnDef fn = eq < 0 ? null : arrow(eq + 1, to);
        if (fn == null || fn.exprBody || !fn.params.isEmpty()) return null;
        List<int[]> st = JsLite.statements(t, fn.from, fn.to);
        if (st.size() != 1) return null;
        int i = st.get(0)[0], end = st.get(0)[1];
        if (i < end && t.get(i).is("await")) i++;
        if (i + 3 >= end || !testIdents.contains(t.get(i).text) || !t.get(i + 1).is(".") || !t.get(i + 2).is("step")) return null;
        int k = i + 3;
        String marker = null;
        if (t.get(k).is(".") && k + 1 < end) { marker = t.get(k + 1).text; k += 2; }
        if (k >= end || !t.get(k).is("(") || k + 1 >= end || !t.get(k + 1).isString()) return null;
        return new String[] { t.get(from + 1).text, t.get(k + 1).text, marker };
    }

    /** Hoists an exporter step function to a subtest (or hook) and binds its name for the {@code await f()} calls. */
    private boolean stepDef(int from, int to, Ctx c) {
        String[] sd = stepDefName(from, to);
        if (sd == null) return false;
        int eq = indexOf(from + 2, to, "=");
        FnDef outer = arrow(eq + 1, to);
        List<int[]> st = JsLite.statements(t, outer.from, outer.to);
        int i = st.get(0)[0], end = st.get(0)[1];
        int open = indexOf(i, end, "(");
        int close = JsLite.close(t, open, end);
        List<int[]> a = JsLite.args(t, open + 1, close);
        FnDef inner = arrow(a.get(a.size() - 1)[0], a.get(a.size() - 1)[1]);
        if (inner == null || inner.exprBody) return false;
        boolean hook = sd[0].startsWith("hook_") && Set.of("beforeAll", "beforeEach", "afterEach", "afterAll").contains(sd[1]);
        Def d = new Def();
        d.name = hook ? sd[1] : name(sd[1]);
        if ("skip".equals(sd[2]) || "fixme".equals(sd[2]) || "only".equals(sd[2])) d.marker = sd[2];
        Ctx inside = new Ctx(c);
        for (int[] s : JsLite.statements(t, inner.from, inner.to)) statement(s[0], s[1], inside, d.body, "  ");
        if (hook) {
            Def h = hooks.computeIfAbsent(d.name, k -> new Def());
            h.name = d.name;
            h.body.append(d.body);
        } else {
            subtests.add(d);
        }
        Val v = new Val(Val.K.FN);
        v.fn = new FnDef();
        v.fn.name = hook ? "" : d.name;     // "" = a hook call: implicit in seleasy
        v.fn.from = -1;
        c.vars.put(sd[0], v);
        return true;
    }

    // ------------------------------------------------------------------ statements

    private void statement(int from, int to, Ctx c, StringBuilder out, String ind) {
        if (from >= to) return;
        if (depth > 12) {
            res.partial(res.source(), "line " + t.get(from).line, trunc(JsLite.text(t, from, to)), "nested too deeply (recursive helper?) — not converted");
            return;
        }
        Tok f = t.get(from);
        int line = f.line;
        pendingScroll = skipScrollWait;
        skipScrollWait = false;
        if (f.type == T.PUNCT && (f.text.equals(";") || f.text.equals("{") && JsLite.close(t, from, to) == to - 1 && to - from == 2)) return;
        if (f.is("return") && to - from == 1) return;
        if (f.is("const") || f.is("let") || f.is("var")) { declaration(from, to, c, out, ind); return; }
        if (f.is("try")) { tryBlock(from, to, c, out, ind); return; }
        if (f.is("if") || f.is("for") || f.is("while") || f.is("do") || f.is("switch")) {
            unsupported(res.source(), line, JsLite.text(t, from, Math.min(to, from + 12)) + " …",
                    "control flow (" + f.text + ") is not converted — rewrite it as seleasy if/loop by hand", out, ind);
            return;
        }
        if (f.is("function") || f.is("async") && from + 1 < to && t.get(from + 1).is("function")) {
            int k = f.is("async") ? from + 2 : from + 1;
            if (k < to && t.get(k).type == T.IDENT) {
                FnDef fn = fnFrom(k + 1, to);
                if (fn != null) { fn.name = t.get(k).text; fn.closure = c; Val v = new Val(Val.K.FN); v.fn = fn; c.vars.put(fn.name, v); }
            }
            return;
        }
        int i = from;
        if (t.get(i).is("await")) i++;
        if (i >= to) return;
        // test.step('name', async () => { … }) inline: its statements, under a comment
        if (testIdents.contains(t.get(i).text) && i + 3 < to && t.get(i + 1).is(".") && t.get(i + 2).is("step")) {
            int open = indexOf(i, to, "(");
            int close = JsLite.close(t, open, to);
            List<int[]> a = JsLite.args(t, open + 1, close);
            FnDef fn = a.isEmpty() ? null : arrow(a.get(a.size() - 1)[0], a.get(a.size() - 1)[1]);
            if (fn != null && !fn.exprBody) {
                if (t.get(a.get(0)[0]).isString()) out.append(ind).append("// step: ").append(comment(t.get(a.get(0)[0]).text)).append('\n');
                Ctx in = new Ctx(c);
                for (int[] s : JsLite.statements(t, fn.from, fn.to)) statement(s[0], s[1], in, out, ind);
                return;
            }
        }
        if (t.get(i).is("expect")) { expect(i, to, c, out, ind, line); return; }
        if (t.get(i).is("console")) {           // logging only
            res.note(res.source(), "line " + line, trunc(JsLite.text(t, from, to)), "console output is not carried over");
            return;
        }
        call(i, to, c, out, ind, line, from);
    }

    private void declaration(int from, int to, Ctx c, StringBuilder out, String ind) {
        int line = t.get(from).line;
        if (from + 1 >= to || t.get(from + 1).type != T.IDENT) {
            unsupported(res.source(), line, JsLite.text(t, from, to), "destructuring is not converted", out, ind);
            return;
        }
        String name = t.get(from + 1).text;
        int eq = indexOf(from + 2, to, "=");
        if (eq < 0) return;
        FnDef fn = arrow(eq + 1, to);
        if (fn != null) { fn.name = name; fn.closure = c; Val v = new Val(Val.K.FN); v.fn = fn; c.vars.put(name, v); return; }
        int i = eq + 1;
        if (i < to && t.get(i).is("await")) i++;
        if (i < to && t.get(i).is("new")) {
            Val o = instance(i, to, c, line, out, ind);
            if (o != null) c.vars.put(name, o);
            return;
        }
        Val v = eval(i, to, c, false);
        if (v != null && (v.k == Val.K.LOC || v.k == Val.K.STR || v.k == Val.K.OBJ || v.k == Val.K.PAGE)) {
            c.vars.put(name, v);
            if (v.approx) res.partial(res.source(), "line " + line, trunc(JsLite.text(t, from, to)), "the locator is approximated");
            return;
        }
        // const x = await page.locator('a').textContent() … : an action with a result
        int before = out.length();
        call(i, to, c, out, ind, line, from);
        if (out.length() == before) return;
    }

    private void tryBlock(int from, int to, Ctx c, StringBuilder out, String ind) {
        int i = from + 1;
        while (i < to) {
            if (t.get(i).is("{")) {
                int close = JsLite.close(t, i, to);
                for (int[] s : JsLite.statements(t, i + 1, close)) statement(s[0], s[1], c, out, ind);
                i = close + 1;
            } else if (t.get(i).is("catch")) {
                int brace = indexOf(i, to, "{");
                if (brace < 0) return;
                int close = JsLite.close(t, brace, to);
                res.warn("line " + t.get(i).line, "catch block", "error handling is not converted: a failing step fails the subtest");
                i = close + 1;
            } else if (t.get(i).is("finally")) {
                i++;
            } else {
                i++;
            }
        }
    }

    // ------------------------------------------------------------------ calls and actions

    /** A call statement: a page/locator action, a helper or page-object method call, or something unsupported. */
    private void call(int i, int to, Ctx c, StringBuilder out, String ind, int line, int stmtFrom) {
        // find the last call in the chain: <receiver>.<method>(<args>)
        Chain ch = chain(i, to);
        if (ch == null) {
            unsupported(res.source(), line, JsLite.text(t, stmtFrom, to), "not a page action or expect assertion", out, ind);
            return;
        }
        // a plain function call: helper(args) / step function
        if (ch.receiverTo == ch.receiverFrom) {
            Val fv = c.get(ch.method);
            if (fv == null && functions.containsKey(ch.method)) { fv = new Val(Val.K.FN); fv.fn = functions.get(ch.method); }
            if (fv != null && fv.k == Val.K.FN) {
                if (fv.fn.from < 0) {                       // an exporter step function: @call, or a hook (implicit)
                    if (!fv.fn.name.isEmpty()) { out.append(ind).append("@call \"").append(fv.fn.name).append("\"\n"); actions++; }
                    return;
                }
                inline(fv.fn, ch, c, null, out, ind, line, stmtFrom);
                return;
            }
            unsupported(res.source(), line, JsLite.text(t, stmtFrom, to), importedNames.contains(ch.method)
                    ? "'" + ch.method + "' is imported from another file — its steps are not converted" : "unknown function '" + ch.method + "'", out, ind);
            return;
        }
        Val recv = eval(ch.receiverFrom, ch.receiverTo, c, true);
        if (recv != null && recv.k == Val.K.OBJ) {
            FnDef m = method(recv.cls, ch.method);
            if (m != null) { inline(m, ch, c, recv, out, ind, line, stmtFrom); return; }
            unsupported(res.source(), line, JsLite.text(t, stmtFrom, to), "page object " + recv.cls.name + " has no method '" + ch.method + "'", out, ind);
            return;
        }
        int u = res.source();
        if (recv != null && recv.k == Val.K.PAGE) { pageAction(ch, c, out, ind, line, u, stmtFrom, to); return; }
        if (recv != null && recv.k == Val.K.LOC) {
            if (recv.loc == null) { out.append(ind).append(refused(ch.method, UNSAFE_SELECTOR, JsLite.text(t, stmtFrom, to), u, line)).append('\n'); return; }
            String l = action(ch.method, recv, ch, c, u, line, stmtFrom, to, out, ind);
            if (l != null) { out.append(ind).append(l).append('\n'); actions++; }
            return;
        }
        String recvText = JsLite.text(t, ch.receiverFrom, ch.receiverTo);
        String why;
        if (recvText.startsWith("page.keyboard") || recvText.startsWith("page.mouse")) why = "keyboard/mouse input without an element has no seleasy equivalent";
        else if (recvText.equals("context") || recvText.equals("browser") || recvText.equals("request")) why = "Playwright's " + recvText + " API has no seleasy equivalent";
        else if (importedNames.contains(recvText.replaceAll("[.(].*", ""))) why = "'" + recvText + "' is imported from another file — its steps are not converted";
        else why = "unrecognised call '" + trunc(recvText + "." + ch.method) + "'";
        unsupported(u, line, JsLite.text(t, stmtFrom, to), why, out, ind);
    }

    private FnDef method(ClassDef cls, String name) {
        for (ClassDef k = cls; k != null; k = k.parent == null ? null : classes.get(k.parent)) {
            if (k.methods.containsKey(name)) return k.methods.get(name);
        }
        return null;
    }

    /** Inlines a helper function or page-object method with its arguments bound to the parameters. */
    private void inline(FnDef fn, Chain ch, Ctx caller, Val self, StringBuilder out, String ind, int line, int stmtFrom) {
        Ctx c = new Ctx(self != null ? self.self : fn.closure != null ? fn.closure : rootOf(caller));
        if (self == null) c.vars.put("page", PAGE);
        List<int[]> a = JsLite.args(t, ch.argsFrom, ch.argsTo);
        for (int k = 0; k < fn.params.size(); k++) {
            String p = fn.params.get(k);
            if (p.startsWith("{")) continue;
            Val v = k < a.size() ? eval(a.get(k)[0], a.get(k)[1], caller, false) : null;
            if (v == null && k < a.size()) {
                res.partial(res.source(), "line " + line, trunc(JsLite.text(t, stmtFrom, ch.argsTo + 1)),
                        "argument '" + p + "' is not a string, number or locator — steps using it are reported");
            }
            if (v != null) c.vars.put(p, v);
        }
        depth++;
        if (fn.exprBody) {
            statement(fn.from, fn.to, c, out, ind);
        } else {
            for (int[] s : JsLite.statements(t, fn.from, fn.to)) statement(s[0], s[1], c, out, ind);
        }
        depth--;
    }

    private Ctx rootOf(Ctx c) {
        Ctx r = c;
        while (r.parent != null) r = r.parent;
        return r;
    }

    /** {@code new Cls(args)} → an instance whose constructor ran with the arguments bound. */
    private Val instance(int at, int to, Ctx c, int line, StringBuilder out, String ind) {
        if (at + 1 >= to || t.get(at + 1).type != T.IDENT) return null;
        String name = t.get(at + 1).text;
        ClassDef cls = classes.get(name);
        if (cls == null) {
            int u = res.source();
            res.partial(u, "line " + line, "new " + name + "(…)", importedNames.contains(name)
                    ? "page object " + name + " is defined in another file — import that file into the same spec to convert its steps"
                    : "unknown class " + name);
            return null;
        }
        Val o = new Val(Val.K.OBJ);
        o.cls = cls;
        o.self = new Ctx(rootOf(c));
        o.self.cls = cls;
        o.self.vars.put("page", PAGE);
        int open = at + 2 < to && t.get(at + 2).is("(") ? at + 2 : -1;
        List<int[]> a = open < 0 ? new ArrayList<int[]>() : JsLite.args(t, open + 1, JsLite.close(t, open, to));
        List<ClassDef> chainOf = new ArrayList<ClassDef>();
        for (ClassDef k = cls; k != null && chainOf.size() < 8; k = k.parent == null ? null : classes.get(k.parent)) chainOf.add(0, k);
        FnDef ctor = null;
        for (ClassDef k : chainOf) if (k.ctor != null) ctor = k.ctor;
        if (ctor != null) {
            for (int k = 0; k < ctor.params.size() && k < a.size(); k++) {
                Val v = eval(a.get(k)[0], a.get(k)[1], c, false);
                if (v != null) o.self.vars.put(ctor.params.get(k), v);
            }
        }
        // field initializers, then constructor assignments (this.x = …)
        for (ClassDef k : chainOf) {
            for (Map.Entry<String, int[]> f : k.fields.entrySet()) {
                Val v = eval(f.getValue()[0], f.getValue()[1], o.self, false);
                if (v != null) o.self.vars.put("this." + f.getKey(), v);
            }
        }
        for (ClassDef k : chainOf) {
            if (k.ctor == null) continue;
            for (int[] s : JsLite.statements(t, k.ctor.from, k.ctor.to)) {
                int i = s[0];
                if (i + 3 < s[1] && t.get(i).is("this") && t.get(i + 1).is(".") && t.get(i + 2).type == T.IDENT && t.get(i + 3).is("=")) {
                    Val v = eval(i + 4, s[1], o.self, false);
                    if (v != null) o.self.vars.put("this." + t.get(i + 2).text, v);
                }
            }
        }
        return o;
    }

    /** {@code <receiver>.<method>(<args>)} at the end of [from, to). */
    private static final class Chain {
        int receiverFrom, receiverTo;   // receiver tokens ([from,from) for a plain call)
        String method;
        int argsFrom, argsTo;           // inside the parentheses
    }

    private Chain chain(int from, int to) {
        int end = to;
        while (end > from && t.get(end - 1).is(";")) end--;
        if (end - from < 3 || !t.get(end - 1).is(")")) return null;
        // the '(' matching the last ')'
        int depth = 0, open = -1;
        for (int k = end - 1; k >= from; k--) {
            Tok x = t.get(k);
            if (x.type != T.PUNCT) continue;
            if (x.text.equals(")") || x.text.equals("]") || x.text.equals("}")) depth++;
            else if (x.text.equals("(") || x.text.equals("[") || x.text.equals("{")) {
                depth--;
                if (depth == 0) { open = k; break; }
            }
        }
        if (open <= from || t.get(open - 1).type != T.IDENT) return null;
        Chain ch = new Chain();
        ch.method = t.get(open - 1).text;
        ch.argsFrom = open + 1;
        ch.argsTo = end - 1;
        ch.receiverFrom = from;
        if (open - 2 >= from && (t.get(open - 2).is(".") || t.get(open - 2).is("?."))) ch.receiverTo = open - 2;
        else if (open - 1 == from) ch.receiverTo = from;
        else return null;
        return ch;
    }

    private void pageAction(Chain ch, Ctx c, StringBuilder out, String ind, int line, int u, int stmtFrom, int to) {
        String m = ch.method;
        List<int[]> a = JsLite.args(t, ch.argsFrom, ch.argsTo);
        String stmt = JsLite.text(t, stmtFrom, to);
        switch (m) {
            case "goto": {
                Val v = a.isEmpty() ? null : eval(a.get(0)[0], a.get(0)[1], c, false);
                String g = v == null ? null : gotoUrl(v, u, line, stmt);
                if (g != null) { out.append(ind).append("goto ").append(g).append('\n'); actions++; }
                else out.append(ind).append(refused("goto", "its URL is not a plain http(s)/file URL or a path", stmt, u, line)).append('\n');
                return;
            }
            case "waitForTimeout": {
                Val v = a.isEmpty() ? null : eval(a.get(0)[0], a.get(0)[1], c, false);
                long ms = v != null && v.literal() ? parseLong(v.text(), -1) : -1;
                if (ms < 0) { unsupported(u, line, stmt, "the wait time is not a number", out, ind); return; }
                if (pendingScroll && ms == 1000) return;   // part of the exporter's scroll
                out.append(ind).append("sleep ").append(Math.max(1, ms)).append('\n');
                actions++;
                return;
            }
            case "goBack": out.append(ind).append("back\n"); actions++; return;
            case "goForward": out.append(ind).append("forward\n"); actions++; return;
            case "reload": out.append(ind).append("refresh\n"); actions++; return;
            case "waitForLoadState": case "waitForNavigation":
                out.append(ind).append("waitready\n");
                actions++;
                return;
            case "waitForSelector": {
                if (a.isEmpty()) break;
                Val sel = selectorArg(a.get(0), c);
                if (sel == null) break;
                if (sel.loc == null) { out.append(ind).append(refused(m, UNSAFE_SELECTOR, stmt, u, line)).append('\n'); return; }
                out.append(ind).append(waitPrefix(a.size() > 1 ? JsLite.text(t, a.get(1)[0], a.get(1)[1]) : "")).append(' ').append(sel.loc).append('\n');
                actions++;
                return;
            }
            default:
        }
        // page.click(sel) / page.fill(sel, v) / page.press(sel, key) … : selector as the first argument
        if (!a.isEmpty() && ACTIONS.contains(m)) {
            Val sel = selectorArg(a.get(0), c);
            if (sel != null) {
                if (sel.loc == null) { out.append(ind).append(refused(m, UNSAFE_SELECTOR, stmt, u, line)).append('\n'); return; }
                Chain rest = new Chain();
                rest.method = m;
                rest.argsFrom = a.size() > 1 ? a.get(1)[0] : ch.argsTo;
                rest.argsTo = ch.argsTo;
                String l = action(m, sel, rest, c, u, line, stmtFrom, to, out, ind);
                if (l != null) { out.append(ind).append(l).append('\n'); actions++; }
                return;
            }
        }
        unsupported(u, line, stmt, "unrecognised page." + m + "(…)", out, ind);
    }

    private static final Set<String> ACTIONS = Set.of("click", "dblclick", "hover", "check", "uncheck", "fill", "type", "press",
            "selectOption", "setInputFiles", "tap", "focus");

    private Val selectorArg(int[] a, Ctx c) {
        Val v = eval(a[0], a[1], c, false);
        if (v == null || !v.literal()) return null;
        String s = pwSelector(v.text());
        return Val.loc(LocatorRanking.unsafe(s) ? null : s, approxSelector(v.text()));
    }

    /** One locator action → a seleasy line (or null: written/reported already). */
    private String action(String m, Val l, Chain ch, Ctx c, int u, int line, int stmtFrom, int to, StringBuilder out, String ind) {
        String sel = l.loc;
        String stmt = JsLite.text(t, stmtFrom, to);
        if (LocatorRanking.unsafe(sel)) return refused(m, UNSAFE_SELECTOR, stmt, u, line);
        if (l.approx) res.partial(u, "line " + line, trunc(stmt), "the locator is approximated (" + sel + ")");
        List<int[]> a = JsLite.args(t, ch.argsFrom, ch.argsTo);
        Val v0 = a.isEmpty() ? null : eval(a.get(0)[0], a.get(0)[1], c, false);
        if (m.equals("click") || m.equals("dblclick") || m.equals("hover") || m.equals("tap")) {
            // Δ189 (verifier): options that change what the action does are reported, not dropped
            for (int[] arg : a) {
                if (!t.get(arg[0]).is("{")) continue;
                List<String> keys = new ArrayList<String>(object(arg[0], arg[1], c).keySet());
                keys.removeAll(List.of("timeout", "force", "noWaitAfter", "trial", "strict"));
                if (!keys.isEmpty()) res.partial(u, "line " + line, trunc(stmt), m + " options " + keys + " are not carried over (a plain " + m + " is used)");
            }
        }
        switch (m) {
            case "click": return "click " + sel;
            case "dblclick": return "doubleclick " + sel;
            case "hover": return "hover " + sel;
            case "check": case "uncheck": case "tap": case "focus":
                res.partial(u, "line " + line, trunc(stmt), m + "() became a click" + (m.endsWith("check") ? " (it toggles; it does not ensure the state)" : ""));
                return "click " + sel;
            case "clear": return "clear " + sel;
            case "scrollIntoViewIfNeeded": return "scroll " + sel;
            case "waitFor": return waitPrefix(JsLite.text(t, ch.argsFrom, ch.argsTo)) + " " + sel;
            case "evaluate": {
                String js = JsLite.text(t, ch.argsFrom, ch.argsTo).replace(" ", "");
                if (js.matches("\\(?el\\)?=>el\\.scrollIntoView\\((true)?\\)")) {
                    skipScrollWait = true;        // GATF's exporter writes scroll as scrollIntoView + waitForTimeout(1000)
                    return "scroll " + sel;
                }
                break;
            }
            case "fill": case "type": case "pressSequentially": {
                if (v0 != null && v0.k == Val.K.STR && v0.parts.equals(List.of(ENV)) && SECRET_FIELD.matcher(sel).find()) {
                    // a password from the environment (as GATF's exporter writes a ${password} step): the same variable
                    if (m.equals("fill")) { out.append(ind).append("clear ").append(sel).append('\n'); actions++; }
                    return "type \"${" + credential("password", u, line, m + " into " + sel) + "}\" " + sel;
                }
                if (v0 == null || !v0.literal()) return refused(m, "the value is not a string literal", stmt, u, line);
                String text = v0.text();
                if (!text.isEmpty() && text.chars().allMatch(ch0 -> ch0 >= 0xE000 && ch0 <= 0xE03D)) return chord(text, sel);
                String v = PickLocator.stepValue(text);
                if (v == null) return refused(m, UNSAFE_VALUE, stmt, u, line);
                if (!text.isEmpty() && SECRET_FIELD.matcher(sel).find()) {
                    v = "${" + credential("password", u, line, m + " into " + sel) + "}";   // Δ189 (verifier): a typed password
                }
                if (m.equals("fill")) { out.append(ind).append("clear ").append(sel).append('\n'); actions++; }
                return "type \"" + v + "\" " + sel;
            }
            case "press": {
                if (v0 == null || !v0.literal()) return refused(m, "the key is not a string literal", stmt, u, line);
                String key = v0.text();
                String code = KEYS.get(key);
                if (code != null) return "chord " + code + " " + sel;
                if (key.codePointCount(0, key.length()) == 1) {
                    String v = PickLocator.stepValue(key);
                    return v == null ? refused(m, UNSAFE_VALUE, stmt, u, line) : "type \"" + v + "\" " + sel;
                }
                return refused(m, "key '" + trunc(key) + "' (a combination or an unknown key) has no seleasy form", stmt, u, line);
            }
            case "selectOption": {
                if (a.isEmpty()) return "select first@0 " + sel;
                int[] arg = a.get(0);
                if (t.get(arg[0]).is("[")) {
                    res.partial(u, "line " + line, trunc(stmt), "several options: only the first is selected");
                    List<int[]> items = JsLite.args(t, arg[0] + 1, JsLite.close(t, arg[0], arg[1]));
                    if (items.isEmpty()) return refused(m, "no option", stmt, u, line);
                    arg = items.get(0);
                }
                if (t.get(arg[0]).is("{")) {
                    Map<String, Val> o = object(arg[0], arg[1], c);
                    if (o.containsKey("index") && o.get("index").literal() && o.get("index").text().matches("\\d+")) return "select index@" + o.get("index").text() + " " + sel;
                    Val lv = o.containsKey("label") ? o.get("label") : o.get("value");
                    if (lv == null || !lv.literal()) return refused(m, "the option is not a string literal", stmt, u, line);
                    String v = PickLocator.stepValue(lv.text());
                    return v == null ? refused(m, UNSAFE_VALUE, stmt, u, line) : "select " + (o.containsKey("label") ? "text" : "value") + "@\"" + v + "\" " + sel;
                }
                Val ov = eval(arg[0], arg[1], c, false);
                if (ov == null || !ov.literal()) return refused(m, "the option is not a string literal", stmt, u, line);
                String v = PickLocator.stepValue(ov.text());
                return v == null ? refused(m, UNSAFE_VALUE, stmt, u, line) : "select value@\"" + v + "\" " + sel;
            }
            case "setInputFiles": {
                Val fv = v0;
                if (a.size() == 1 && t.get(a.get(0)[0]).is("[")) {
                    List<int[]> items = JsLite.args(t, a.get(0)[0] + 1, JsLite.close(t, a.get(0)[0], a.get(0)[1]));
                    if (items.size() > 1) res.partial(u, "line " + line, trunc(stmt), "several files: only the first is uploaded");
                    fv = items.isEmpty() ? null : eval(items.get(0)[0], items.get(0)[1], c, false);
                }
                if (fv == null || !fv.literal()) return refused(m, "the file is not a string literal", stmt, u, line);
                String f = PickLocator.stepValue(fv.text());
                return f == null ? refused(m, UNSAFE_VALUE, stmt, u, line) : "upload \"" + f + "\" " + sel;
            }
            default:
        }
        res.partial(u, "line " + line, trunc(stmt), "unrecognised action '" + m + "'");
        return "// UNSUPPORTED: " + comment(trunc(stmt));
    }

    /** Selenium {@code Keys} code points for Playwright key names ({@code chord} sends them as keys, not text). */
    private static final Map<String, String> KEYS = Map.ofEntries(Map.entry("Enter", "\\uE007"), Map.entry("Tab", "\\uE004"),
            Map.entry("Escape", "\\uE00C"), Map.entry("Backspace", "\\uE003"), Map.entry("Delete", "\\uE017"), Map.entry("ArrowUp", "\\uE013"),
            Map.entry("ArrowDown", "\\uE015"), Map.entry("ArrowLeft", "\\uE012"), Map.entry("ArrowRight", "\\uE014"), Map.entry("Home", "\\uE011"),
            Map.entry("End", "\\uE010"), Map.entry("PageUp", "\\uE00E"), Map.entry("PageDown", "\\uE00F"), Map.entry("Space", "\\uE00D"),
            Map.entry("Insert", "\\uE016"), Map.entry("F1", "\\uE031"), Map.entry("F2", "\\uE032"), Map.entry("F3", "\\uE033"),
            Map.entry("F4", "\\uE034"), Map.entry("F5", "\\uE035"), Map.entry("F6", "\\uE036"), Map.entry("F7", "\\uE037"),
            Map.entry("F8", "\\uE038"), Map.entry("F9", "\\uE039"), Map.entry("F10", "\\uE03A"), Map.entry("F11", "\\uE03B"),
            Map.entry("F12", "\\uE03C"));

    private static String chord(String keys, String sel) {
        StringBuilder b = new StringBuilder("chord ");
        for (int k = 0; k < keys.length(); k++) b.append(String.format("\\u%04X", (int) keys.charAt(k)));
        return b.append(' ').append(sel).toString();
    }

    private boolean skipScrollWait, pendingScroll;
    private int evalDepth;

    /** A field whose typed value is a credential: password / passcode / secret / token / OTP / PIN inputs. */
    private static final Pattern SECRET_FIELD = Pattern.compile("(?i)pass(word|wd|code|phrase)?|pwd|secret|token|\\botp\\b|\\bpin\\b|type=.?password");

    // ------------------------------------------------------------------ expect

    private void expect(int i, int to, Ctx c, StringBuilder out, String ind, int line) {
        int u = res.source();
        String stmt = JsLite.text(t, i, to);
        boolean soft = false;
        int k = i + 1;
        if (k + 1 < to && t.get(k).is(".") && t.get(k + 1).is("soft")) { soft = true; k += 2; }
        if (k < to && t.get(k).is(".") && k + 1 < to && t.get(k + 1).is("poll")) { unsupported(u, line, stmt, "expect.poll is not converted", out, ind); return; }
        if (k >= to || !t.get(k).is("(")) { unsupported(u, line, stmt, "not an expect(…) assertion", out, ind); return; }
        int close = JsLite.close(t, k, to);
        List<int[]> subj = JsLite.args(t, k + 1, close);
        int j = close + 1;
        boolean not = false;
        if (j + 1 < to && t.get(j).is(".") && t.get(j + 1).is("not")) { not = true; j += 2; }
        if (j + 2 >= to || !t.get(j).is(".") || t.get(j + 1).type != T.IDENT || !t.get(j + 2).is("(")) {
            unsupported(u, line, stmt, "not an expect(…).matcher(…) assertion", out, ind);
            return;
        }
        String matcher = t.get(j + 1).text;
        int aclose = JsLite.close(t, j + 2, to);
        List<int[]> a = JsLite.args(t, j + 3, aclose);
        Val s = subj.isEmpty() ? null : eval(subj.get(0)[0], subj.get(0)[1], c, true);
        String op = soft ? "??~ " : "?? ";
        String l = s == null ? null : expectLine(op, s, matcher, not, a, c, u, line, stmt);
        if (l == null) {
            if (s == null || (s.k != Val.K.LOC && s.k != Val.K.PAGE)) {
                unsupported(u, line, stmt, "could not resolve the asserted element", out, ind);
            } else {
                unsupported(u, line, stmt, "assertion '" + (not ? "not." : "") + matcher + "' has no direct seleasy equivalent", out, ind);
            }
            return;
        }
        if (soft && !l.startsWith("??~") && !l.startsWith("//")) res.partial(u, "line " + line, trunc(stmt), "a soft wait became a hard one");
        out.append(ind).append(l).append('\n');
        if (!l.startsWith("//")) actions++;
    }

    private String expectLine(String op, Val s, String matcher, boolean not, List<int[]> a, Ctx c, int u, int line, String stmt) {
        Val v0 = a.isEmpty() ? null : eval(a.get(0)[0], a.get(0)[1], c, false);
        boolean regexArg = !a.isEmpty() && t.get(a.get(0)[0]).type == T.REGEX;
        if (s.k == Val.K.PAGE) {
            if (!matcher.equals("toHaveURL") && !matcher.equals("toHaveTitle")) return null;
            if (regexArg) return null;
            if (v0 == null || v0.k != Val.K.STR) return null;
            String v = value(v0);
            if (v == null) return refused(matcher, UNSAFE_VALUE, stmt, u, line);
            return op + (matcher.equals("toHaveURL") ? "currentUrl" : "title") + (not ? " !=\"" : " =\"") + v + "\"";
        }
        if (s.k != Val.K.LOC) return null;
        String sel = s.loc;
        if (sel == null) return refused(matcher, UNSAFE_SELECTOR, stmt, u, line);
        if (LocatorRanking.unsafe(sel)) return refused(matcher, UNSAFE_SELECTOR, stmt, u, line);
        if (s.approx) res.partial(u, "line " + line, trunc(stmt), "the locator is approximated (" + sel + ")");
        String wait = op.equals("??~ ") ? "?? " : op;    // a soft wait: seleasy's ??~ needs an assertion
        switch (matcher) {
            case "toBeVisible": return op + sel + " visible =\"" + !not + "\"";
            case "toBeHidden": return op + sel + " visible =\"" + not + "\"";
            case "toBeEnabled": return op + sel + " enabled =\"" + !not + "\"";
            case "toBeDisabled": return op + sel + " enabled =\"" + not + "\"";
            case "toBeAttached": {
                boolean attached = !not && !JsLite.text(t, a.isEmpty() ? 0 : a.get(0)[0], a.isEmpty() ? 0 : a.get(0)[1]).replace(" ", "").contains("attached:false");
                return (attached ? wait : "??+ ") + sel;
            }
            case "toHaveCount":
                if (v0 != null && v0.literal() && v0.text().equals("0")) return (not ? wait : "??+ ") + sel;
                if (v0 != null && v0.literal() && v0.text().equals("1") && !not) return wait + sel;
                return null;
            case "toBeChecked":
                if (not || !a.isEmpty()) return null;
                return op + sel + " attr@checked =\"true\"";
            case "toHaveText": case "toContainText": case "toHaveValue": case "toHaveId": case "toHaveClass": {
                if (regexArg || v0 == null || !v0.literal()) return null;
                String v = PickLocator.stepValue(v0.text());
                if (v == null) return refused(matcher, UNSAFE_VALUE, stmt, u, line);
                if (matcher.equals("toContainText")) {
                    // Δ189: the transpiler only compiles the single-quoted form (text %"v"% does not), so v must not need escaping
                    if (not || v.contains("%") || v.contains("'") || v.contains("\\") || v.contains("\"")) return null;
                    return op + sel + " text %'" + v + "'%";
                }
                String prop = matcher.equals("toHaveText") ? "text" : matcher.equals("toHaveValue") ? "attr@value"
                        : matcher.equals("toHaveId") ? "attr@id" : "attr@class";
                return op + sel + " " + prop + (not ? " !=\"" : " =\"") + v + "\"";
            }
            case "toHaveAttribute": case "toHaveCSS": {
                if (a.size() < 2) return null;
                Val n = eval(a.get(0)[0], a.get(0)[1], c, false), v1 = eval(a.get(1)[0], a.get(1)[1], c, false);
                if (n == null || !n.literal() || !n.text().matches("[A-Za-z_:][A-Za-z0-9_:.-]*")) return null;
                if (t.get(a.get(1)[0]).type == T.REGEX || v1 == null || !v1.literal()) return null;
                String v = PickLocator.stepValue(v1.text());
                if (v == null) return refused(matcher, UNSAFE_VALUE, stmt, u, line);
                return op + sel + " " + (matcher.equals("toHaveCSS") ? "cssvalue@" : "attr@") + n.text() + (not ? " !=\"" : " =\"") + v + "\"";
            }
            default:
                return null;
        }
    }

    /** A seleasy value for an assertion (inside "…"): literal parts through stepValue, ${baseUrl} kept. */
    private String value(Val v) {
        StringBuilder b = new StringBuilder();
        boolean templated = v.parts.contains(BASE);
        for (String p : v.parts) {
            if (p.equals(BASE)) { b.append("${baseUrl}"); continue; }
            if (p.equals(ENV)) return null;
            String s = PickLocator.stepValue(p);
            if (s == null) return null;
            // Δ189 (verifier): with ${baseUrl} the whole value is templated, so a '#' must be in unparsed content too
            if (templated && p.indexOf('#') >= 0 && !s.startsWith("#[[")) {
                if (p.contains("]]#") || p.contains("#[[")) return null;
                s = "#[[" + s + "]]#";
            }
            b.append(s);
        }
        return b.toString();
    }

    // ------------------------------------------------------------------ expressions

    /**
     * Evaluates [from, to): string literals and '+' concatenations, {@code process.env.X} / {@code env('X')} for the
     * base URL, {@code page}, locator chains, variables, {@code this.x} fields and getters. Null when it cannot.
     */
    private Val eval(int from, int to, Ctx c, boolean allowLocator) {
        if (from >= to || evalDepth > 200) return null;   // Δ189 (verifier): ((((… a few thousand deep must not overflow
        evalDepth++;
        try {
            return eval0(from, to, c, allowLocator);
        } finally {
            evalDepth--;
        }
    }

    private Val eval0(int from, int to, Ctx c, boolean allowLocator) {
        if (t.get(from).is("await")) from++;
        if (from >= to) return null;
        // strip "as Type" / "!" (TypeScript)
        int asAt = indexOf(from, to, "as");
        if (asAt > from) to = asAt;
        while (to > from && t.get(to - 1).is("!")) to--;
        // concatenation
        List<int[]> plus = split(from, to, "+");
        if (plus.size() > 1) {
            Val r = new Val(Val.K.STR);
            r.parts = new ArrayList<String>();
            for (int[] p : plus) {
                Val v = eval(p[0], p[1], c, false);
                if (v == null || v.k != Val.K.STR) return null;
                r.parts.addAll(v.parts);
            }
            return r;
        }
        Tok f = t.get(from);
        if (to - from == 1) {
            if (f.isString()) return Val.str(f.text);
            if (f.type == T.NUMBER) return Val.str(f.text);
            if (f.type == T.TEMPLATE) return template(f, c);
            if (f.is("this")) return member(from, to, c);
            if (f.type == T.IDENT) {
                if (f.is("page")) return c.get("page") != null ? c.get("page") : PAGE;
                Val v = c.get(f.text);
                return v;
            }
            return null;
        }
        if (f.is("(") && JsLite.close(t, from, to) == to - 1) return eval(from + 1, to - 1, c, allowLocator);
        // process.env.X / process.env['X'] / env('X')
        if (f.is("process") && to - from >= 4 && t.get(from + 1).is(".") && t.get(from + 2).is("env")) {
            String name = t.get(from + 3).is(".") && from + 4 < to ? t.get(from + 4).text
                    : t.get(from + 3).is("[") && from + 4 < to && t.get(from + 4).isString() ? t.get(from + 4).text : null;
            return envVal(name);
        }
        if (f.is("env") && to - from == 4 && t.get(from + 1).is("(") && t.get(from + 2).isString()) return envVal(t.get(from + 2).text);
        if (f.is("new")) return instance(from, to, c, f.line, null, null);
        if (f.is("this") || f.type == T.IDENT) return member(from, to, c);
        return null;
    }

    private Val envVal(String name) {
        if (name == null) return null;
        if (!envBase.containsKey(name)) {
            Val v = new Val(Val.K.STR);
            v.parts = new ArrayList<String>();
            v.parts.add(ENV);
            return v;
        }
        Val v = new Val(Val.K.STR);
        v.parts = new ArrayList<String>();
        v.parts.add(BASE);
        return v;
    }

    /** `…` without ${…} is a string; `${BASE}/x` is not resolved (Δ163a: template text never becomes a reference). */
    private Val template(Tok f, Ctx c) {
        if (!f.interpolated) return Val.str(f.text);
        // only substitutions of string constants defined in the spec ("const USER = 'x'") are resolved
        Matcher m = Pattern.compile("\\$\\{\\s*([A-Za-z_$][\\w$]*)\\s*\\}").matcher(f.text);
        StringBuilder b = new StringBuilder();
        int last = 0;
        while (m.find()) {
            Val v = c.get(m.group(1));
            if (v == null || !v.literal()) return null;
            b.append(f.text, last, m.start()).append(v.text());
            last = m.end();
        }
        if (b.length() == 0 && last == 0) return null;
        b.append(f.text.substring(last));
        return b.indexOf("${") >= 0 ? null : Val.str(b.toString());
    }

    private List<int[]> split(int from, int to, String op) {
        List<int[]> out = new ArrayList<int[]>();
        int depth = 0, start = from;
        for (int k = from; k < to; k++) {
            Tok x = t.get(k);
            if (x.type != T.PUNCT) continue;
            if (x.text.equals("(") || x.text.equals("[") || x.text.equals("{")) depth++;
            else if (x.text.equals(")") || x.text.equals("]") || x.text.equals("}")) depth--;
            else if (depth == 0 && x.text.equals(op)) { out.add(new int[] { start, k }); start = k + 1; }
        }
        out.add(new int[] { start, to });
        return out;
    }

    /** {@code page.locator('x').first()}, {@code this.page.getByRole(…)}, {@code lp.submit}, {@code this.user} … */
    private Val member(int from, int to, Ctx c) {
        int i = from;
        Val cur;
        Tok f = t.get(i);
        if (f.is("this")) {
            Ctx self = c.self();
            if (self == null) return null;
            i++;
            if (i == to) {                                   // this.method(): the instance itself
                Val o = new Val(Val.K.OBJ);
                o.cls = self.cls;
                o.self = self;
                return o;
            }
            if (i + 1 < to && t.get(i).is(".") && t.get(i + 1).type == T.IDENT) {
                String field = t.get(i + 1).text;
                cur = self.vars.get("this." + field);
                if (cur == null && field.equals("page")) cur = PAGE;
                if (cur == null) {
                    FnDef g = getter(self.cls, field);
                    if (g != null) cur = getterValue(g, self);
                }
                if (cur == null) return null;
                i += 2;
            } else {
                return null;
            }
        } else {
            cur = c.get(f.text);
            if (cur == null && f.is("page")) cur = PAGE;
            if (cur == null) return null;
            i++;
        }
        while (i < to) {
            if (!(t.get(i).is(".") || t.get(i).is("?.")) || i + 1 >= to || t.get(i + 1).type != T.IDENT) return null;
            String name = t.get(i + 1).text;
            i += 2;
            List<int[]> args = null;
            if (i < to && t.get(i).is("(")) {
                int close = JsLite.close(t, i, to);
                args = JsLite.args(t, i + 1, close);
                i = close + 1;
            }
            cur = step(cur, name, args, c);
            if (cur == null) return null;
        }
        return cur;
    }

    private FnDef getter(ClassDef cls, String name) {
        for (ClassDef k = cls; k != null; k = k.parent == null ? null : classes.get(k.parent)) if (k.getters.containsKey(name)) return k.getters.get(name);
        return null;
    }

    private Val getterValue(FnDef g, Ctx self) {
        for (int[] s : JsLite.statements(t, g.from, g.to)) {
            if (t.get(s[0]).is("return")) return eval(s[0] + 1, s[1], self, true);
        }
        return null;
    }

    /** One member access or call on a value. */
    private Val step(Val cur, String name, List<int[]> args, Ctx c) {
        if (cur.k == Val.K.OBJ && args == null) {
            Val f = cur.self.vars.get("this." + name);
            if (f != null) return f;
            FnDef g = getter(cur.cls, name);
            return g == null ? null : getterValue(g, cur.self);
        }
        if (cur.k == Val.K.PAGE && args != null) return root(name, args, c);
        if (cur.k == Val.K.LOC && args != null) return refine(cur, name, args, c);
        return null;
    }

    /** page.locator / getBy* → a locator value; null for anything else. */
    private Val root(String name, List<int[]> args, Ctx c) {
        Val a0 = args.isEmpty() ? null : eval(args.get(0)[0], args.get(0)[1], c, false);
        boolean regex = !args.isEmpty() && t.get(args.get(0)[0]).type == T.REGEX;
        Map<String, Val> opts = args.size() > 1 && t.get(args.get(1)[0]).is("{") ? object(args.get(1)[0], args.get(1)[1], c) : new HashMap<String, Val>();
        boolean exact = opts.containsKey("exact") && opts.get("exact").literal() && opts.get("exact").text().equals("true");
        String sv = regex ? t.get(args.get(0)[0]).text : a0 != null && a0.literal() ? a0.text() : null;
        if (sv == null) return null;
        String loc;
        boolean approx = false;
        switch (name) {
            case "locator":
                if (regex) return null;
                loc = pwSelector(sv);
                approx = approxSelector(sv);
                if (opts.containsKey("hasText") || opts.containsKey("has")) approx = true;
                break;
            case "getByRole": {
                if (regex || !sv.matches("[A-Za-z][A-Za-z0-9-]*")) return Val.loc(null, false);
                StringBuilder b = new StringBuilder("role@").append(sv.toLowerCase(Locale.ROOT));
                if (opts.containsKey("name")) {
                    int[] na = null;
                    for (int[] e : JsLite.args(t, args.get(1)[0] + 1, JsLite.close(t, args.get(1)[0], args.get(1)[1]))) {
                        if (t.get(e[0]).is("name")) na = e;
                    }
                    String nv = semanticValue(opts.get("name"), na == null ? null : t.get(indexOf(na[0], na[1], ":") + 1), exact, false);
                    if (nv == null) return Val.loc(null, false);
                    b.append("[name=").append(nv).append(']');
                }
                for (String flag : List.of("checked", "disabled", "expanded", "pressed", "selected")) {
                    if (opts.containsKey(flag)) b.append('[').append(flag).append(opts.get(flag).literal() && opts.get(flag).text().equals("false") ? "=false" : "").append(']');
                }
                if (opts.containsKey("level") && opts.get("level").literal() && opts.get("level").text().matches("\\d+")) b.append("[level=").append(opts.get("level").text()).append(']');
                if (opts.containsKey("includeHidden")) b.append("[include-hidden]");
                loc = b.toString();
                break;
            }
            case "getByText": case "getByLabel": case "getByPlaceholder": case "getByAltText": case "getByTitle": case "getByTestId": {
                String kind = name.equals("getByText") ? "text" : name.equals("getByLabel") ? "label" : name.equals("getByPlaceholder") ? "placeholder"
                        : name.equals("getByAltText") ? "alt" : name.equals("getByTitle") ? "title" : "testid";
                String v;
                if (kind.equals("testid")) {
                    if (regex) return Val.loc(null, false);
                    v = quoteSem(sv);
                } else if (kind.equals("text")) {
                    v = regex ? quoteSem(sv) : sv.indexOf('"') >= 0 ? null : "\"" + (exact ? "=" : "") + sv + "\"";
                } else {
                    v = semanticValue(Val.str(sv), regex ? t.get(args.get(0)[0]) : null, exact, true);
                }
                if (v == null) return Val.loc(null, false);
                loc = kind + "@" + v;
                break;
            }
            case "frameLocator":
                return null;
            default:
                return null;
        }
        return Val.loc(LocatorRanking.unsafe(loc) ? null : loc, approx);
    }

    /** A semantic value: regex as is; else "=x" (exact) or "~x" (Playwright's default: substring), quoted. */
    private String semanticValue(Val v, Tok regexTok, boolean exact, boolean bare) {
        if (regexTok != null && regexTok.type == T.REGEX) return quoteSem(regexTok.text);
        if (v == null || !v.literal() || v.text().isEmpty()) return null;
        return quoteSem((exact ? "=" : "~") + v.text());
    }

    /** Quotes a semantic-locator value when it has spaces or brackets; null when it cannot be quoted safely. */
    private static String quoteSem(String v) {
        if (v.indexOf(']') >= 0 || v.indexOf('[') >= 0) return null;
        if (v.matches("[A-Za-z0-9_~=./:-]+")) return v;
        if (v.indexOf('\'') < 0) return "'" + v + "'";
        if (v.indexOf('"') < 0) return "\"" + v + "\"";
        return null;
    }

    /** .first() / .filter({ visible: true }) are what seleasy does anyway; .nth/.last/.locator/.filter(hasText) approximate. */
    private Val refine(Val cur, String name, List<int[]> args, Ctx c) {
        switch (name) {
            case "first": return cur;
            case "filter": {
                Map<String, Val> o = args.isEmpty() || !t.get(args.get(0)[0]).is("{") ? new HashMap<String, Val>() : object(args.get(0)[0], args.get(0)[1], c);
                if (o.size() == 1 && o.containsKey("visible")) return cur;
                Val r = Val.loc(cur.loc, true);
                return r;
            }
            case "nth": case "last":
                return Val.loc(cur.loc, true);
            case "locator": {
                Val sub = root("locator", args, c);
                if (sub == null || sub.loc == null || cur.loc == null) return sub == null ? null : Val.loc(null, false);
                if (cur.loc.startsWith("css@") && sub.loc.startsWith("css@")) {
                    String a = unq(cur.loc.substring(4)), b = unq(sub.loc.substring(4));
                    String l = "css@" + q(a + " " + b);
                    return Val.loc(LocatorRanking.unsafe(l) ? null : l, cur.approx || sub.approx);
                }
                return Val.loc(sub.loc, true);
            }
            case "getByRole": case "getByText": case "getByLabel": case "getByPlaceholder": case "getByAltText": case "getByTitle": case "getByTestId": {
                Val sub = root(name, args, c);
                return sub == null ? null : Val.loc(sub.loc, true);     // scoped to cur: approximated as page-wide
            }
            default:
                return null;
        }
    }

    private static String unq(String s) {
        if (s.length() >= 2 && (s.charAt(0) == '"' || s.charAt(0) == '\'') && s.charAt(s.length() - 1) == s.charAt(0)) {
            return s.substring(1, s.length() - 1).replace("\\\"", "\"");
        }
        return s;
    }

    /** {@code { a: 'x', b: true, c: 2 }} → name → value (literals only). */
    private Map<String, Val> object(int from, int to, Ctx c) {
        Map<String, Val> m = new LinkedHashMap<String, Val>();
        int close = JsLite.close(t, from, to);
        for (int[] e : JsLite.args(t, from + 1, close)) {
            if (e[1] - e[0] < 1) continue;
            String key = t.get(e[0]).text;
            int colon = indexOf(e[0], e[1], ":");
            if (colon < 0) { Val sv = c.get(key); m.put(key, sv == null ? new Val(Val.K.OTHER) : sv); continue; }   // { name } shorthand
            Val v = eval(colon + 1, e[1], c, false);
            if (v == null && colon + 2 == e[1] && t.get(colon + 1).type == T.IDENT) v = Val.str(t.get(colon + 1).text);   // true / false
            if (v == null && colon + 2 == e[1] && t.get(colon + 1).type == T.REGEX) v = Val.str(t.get(colon + 1).text);
            m.put(key, v == null ? new Val(Val.K.OTHER) : v);
        }
        return m;
    }

    // ------------------------------------------------------------------ helpers

    /** A goto URL: an absolute literal through {@link PickLocator#gotoUrl}; a path → ${baseUrl}/path. */
    private String gotoUrl(Val v, int u, int line, String stmt) {
        if (v.k != Val.K.STR) return null;
        if (v.literal()) {
            String url = v.text();
            if (url.startsWith("/") || (!url.contains(":") && !url.isEmpty() && !url.startsWith("."))) {
                String path = basePath(url.startsWith("/") ? url : "/" + url);
                if (path == null) return null;
                res.note(u, "line " + line, trunc(stmt), "a relative URL: set baseUrl in gatf-config (Playwright's use.baseURL)");
                return "${baseUrl}" + path;
            }
            return secretQuery(PickLocator.gotoUrl(url), u, line);
        }
        // ${baseUrl} + a path
        if (!v.parts.get(0).equals(BASE)) return null;
        StringBuilder rest = new StringBuilder();
        for (int k = 1; k < v.parts.size(); k++) {
            if (v.parts.get(k).equals(BASE)) return null;
            rest.append(v.parts.get(k));
        }
        String path = rest.toString();
        if (path.isEmpty()) return "${baseUrl}";
        String p = basePath(path);
        return p == null ? null : "${baseUrl}" + p;
    }

    /**
     * Δ189 (verifier): the part of a URL after {@code ${baseUrl}}. The whole goto line is templated because of the
     * reference, so a path with '#' or '$' is wrapped as Velocity unparsed content; one that would end the block or
     * reach evaluate's own rewrites is refused. Characters a URL cannot hold are refused by {@link PickLocator#gotoUrl}.
     */
    private static String basePath(String path) {
        String probe = PickLocator.gotoUrl("http://h" + (path.startsWith("/") || path.startsWith("?") ? "" : "/") + path);
        if (probe == null) return null;
        if (path.indexOf('#') < 0 && path.indexOf('$') < 0) return path;
        if (path.contains("]]#") || path.contains("$v{") || path.contains("$p{") || path.contains("$P{") || path.contains("#[[")) return null;
        return "#[[" + path + "]]#";
    }

    /** Δ189 (verifier): a literal credential in a goto URL's query (?token=…) becomes a variable. */
    private String secretQuery(String url, int u, int line) {
        if (url == null || url.indexOf('?') < 0 || url.startsWith("#[[")) return url;
        String head = url.substring(0, url.indexOf('?') + 1);
        StringBuilder q = new StringBuilder();
        for (String kv : url.substring(url.indexOf('?') + 1).split("&", -1)) {
            int eq = kv.indexOf('=');
            if (q.length() > 0) q.append('&');
            if (eq > 0 && kv.substring(0, eq).matches("[A-Za-z_][A-Za-z0-9_]*") && ImportSecrets.isSecretName(kv.substring(0, eq)) && eq + 1 < kv.length()) {
                String name = credential(kv.substring(0, eq), u, line, "URL parameter " + kv.substring(0, eq));
                q.append(kv, 0, eq + 1).append("${").append(name).append('}');
            } else {
                q.append(kv);
            }
        }
        return head + q;
    }

    /**
     * Δ189 (verifier): a literal credential in a spec (a password typed into a password field, a token in a URL) becomes
     * a gatf-config variable with an empty value; the name is a letters/digits/_ identifier, never template text.
     */
    private String credential(String base, int u, int line, String construct) {
        String name = ImportSecrets.varName(base);
        if (res.variables == null) res.variables = new LinkedHashMap<String, Object>();
        res.variables.putIfAbsent(name, "");
        res.partial(u, "line " + line, construct, "literal credential replaced by ${" + name + "}: set " + name
                + " from an environment variable or secret reference (the value is not written anywhere)");
        return name;
    }

    private void unsupported(int u, int line, String stmt, String why, StringBuilder out, String ind) {
        res.partial(u, "line " + line, trunc(stmt), why);
        out.append(ind).append("// UNSUPPORTED: ").append(comment(trunc(stmt))).append('\n');
    }

    /** Δ163a: the fixed comment written instead of an imported step whose text cannot be carried safely; reported too. */
    private String refused(String what, String why, String stmt, int u, int line) {
        res.partial(u, "line " + line, trunc(stmt), "'" + what + "' not converted: " + why);
        return "// UNSUPPORTED: '" + what + "' not converted: " + why;
    }

    /** Δ145c: waitFor / waitForSelector with {@code state: 'detached' | 'hidden'} waits until gone ({@code ??+}); otherwise until found. */
    static String waitPrefix(String args) {
        return args != null && Pattern.compile("state\\s*:\\s*[\"'`](?:detached|hidden)[\"'`]").matcher(args).find() ? "??+" : "??";
    }

    // ---- selector translation --------------------------------------------------------------------

    // Playwright selector string → seleasy selector (id@/css@/xpath@/text@).
    String pwSelector(String raw) {
        if (raw == null) return "css@\"\"";
        String s = raw.trim();
        if (s.startsWith("xpath=")) return xp(s.substring(6));
        if (s.startsWith("//") || s.startsWith("(//")) return xp(s);
        if (s.startsWith("text=")) return "text@" + q(stripQuotes(s.substring(5)));
        if (s.startsWith("css=")) s = s.substring(4);
        if (s.startsWith("id=")) return "id@" + q(s.substring(3));
        if (s.startsWith("data-testid=")) return "testid@" + q(stripQuotes(s.substring(12)));
        // pure #id (no combinators/spaces) → id@
        if (s.matches("#[A-Za-z][\\w-]*")) return "id@" + s.substring(1);
        return "css@" + q(idAttr(s));
    }

    /**
     * Δ189: {@code form#login .x} → {@code form[id="login"] .x}: the same CSS, without the '#' + letter that the Δ148
     * gate ({@link LocatorRanking#unsafe}) refuses (it reads like a Velocity directive). Quoted and bracketed parts are kept.
     */
    static String idAttr(String css) {
        StringBuilder b = new StringBuilder();
        char quote = 0;
        int bracket = 0;
        for (int i = 0; i < css.length(); i++) {
            char c = css.charAt(i);
            if (quote != 0) { b.append(c); if (c == quote && css.charAt(i - 1) != '\\') quote = 0; continue; }
            if (c == '"' || c == '\'') { quote = c; b.append(c); continue; }
            if (c == '[') bracket++;
            if (c == ']') bracket--;
            if (c == '#' && bracket == 0 && i + 1 < css.length() && Character.isLetter(css.charAt(i + 1))) {
                int j = i + 1;
                while (j < css.length() && (Character.isLetterOrDigit(css.charAt(j)) || css.charAt(j) == '-' || css.charAt(j) == '_')) j++;
                b.append("[id=\"").append(css, i + 1, j).append("\"]");
                i = j - 1;
                continue;
            }
            b.append(c);
        }
        return b.toString();
    }

    /** Playwright-only selector syntax a browser's CSS engine does not understand: the result is approximate. */
    private static boolean approxSelector(String raw) {
        String s = raw.trim();
        return s.contains(">>") || s.contains(":has-text(") || s.contains(":text(") || s.contains(":text-is(") || s.contains(":visible")
                || s.contains(":nth-match(") || s.startsWith("internal:") || s.startsWith("role=") || s.contains(":right-of(")
                || s.contains(":left-of(") || s.contains(":above(") || s.contains(":below(") || s.contains(":near(");
    }

    // quote a selector value, choosing a wrapper that avoids collision with inner quotes
    private static String q(String v) {
        if (v.indexOf('"') >= 0 && v.indexOf('\'') < 0) return "'" + v + "'";
        return "\"" + v.replace("\"", "\\\"") + "\"";
    }

    private static String xp(String x) {
        String t = x.trim();
        if (t.indexOf('"') >= 0 && t.indexOf('\'') < 0) return "xpath@'" + t + "'";
        return "xpath@\"" + t.replace("\"", "\\\"") + "\"";
    }

    private static String stripQuotes(String s) {
        String t = s.trim();
        if (t.length() >= 2 && (t.charAt(0) == '"' || t.charAt(0) == '\'' || t.charAt(0) == '`')
                && t.charAt(t.length() - 1) == t.charAt(0)) {
            return t.substring(1, t.length() - 1);
        }
        return t;
    }

    private static long parseLong(String s, long def) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            try {
                return (long) Double.parseDouble(s.trim());
            } catch (NumberFormatException e2) {
                return def;
            }
        }
    }

    static final String UNSAFE_SELECTOR = "its selector has '$', '#' before a letter or a control character (seleasy would template it)";
    static final String UNSAFE_VALUE = "its value cannot be carried literally (']]#', '$v{', '$p{' or a quote in a text locator)";

    /** A subtest name: no quote, backslash, control character, '$' or '#'+letter; not a reserved-keyword prefix; unique. */
    private String name(String raw) {
        String n = raw.replaceAll("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]", " ").replace('"', '\'').replace('\\', '/').replace('$', '_')
                .replaceAll("#(?=\\p{L})", "# ").trim();
        if (n.isEmpty()) n = "test";
        for (String r : List.of("loop over", "begin code in", "end code", "if", "ifnot", "else if", "else ifnot", "else", "wait till visible", "wait for")) {
            if (r.startsWith(n)) { n = "test " + n; break; }
        }
        String base = n;
        for (int i = 2; !testNames.add(n); i++) n = base + " (" + i + ")";
        return n;
    }

    /** Text for a seleasy comment: one line, no control or line-separator characters. */
    private static String comment(String s) {
        return ImportSecrets.redactText(s).replaceAll("[\\x00-\\x1f\\x7f\\u0085\\u2028\\u2029]", " ");
    }

    private static String trunc(String s) {
        String x = s.replaceAll("\\s+", " ").trim();
        return x.length() > 120 ? x.substring(0, 117) + "..." : x;
    }

    private static String safeName(String s) {
        if (s == null || s.trim().isEmpty()) return "imported";
        return s.trim().replaceAll("[^A-Za-z0-9_-]", "_");
    }
}
