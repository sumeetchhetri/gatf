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
package com.gatf.docsteps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.gatf.protocol.ws.StreamStepSpec;

/**
 * Δ194: the parsed form of one {@code excel …} / {@code pdf …} / {@code email …} seleasy step. Pure: no I/O.
 *
 * <pre>
 * excel read  FILE [sheet NAME] cell REF | range REF | table [REF]   into VAR
 * excel write FILE [sheet NAME] cell REF value TEXT | range REF from VAR | table REF from VAR
 * pdf text    FILE [pages N|N-M] into VAR
 * pdf tables  FILE [header each|first|none] [skip N] [index N] into VAR
 * pdf fields  FILE into VAR
 * email send    to ADDR [to ADDR]… [cc ADDR]… [from ADDR] [subject TEXT] [body TEXT] [html TEXT] [attach FILE]…
 *               [server smtp://HOST:PORT|smtps://HOST:PORT] [user NAME] [password ${secret:REF}]
 * email receive server imap://…|imaps://…|pop3://…|pop3s://… [user NAME] [password ${secret:REF}] [folder NAME]
 *               [from RE] [to RE] [subject RE] [body RE] [attachment RE] [attachfile FILE] [within MS] [saveto DIR]
 *               [delete] [into VAR]
 * </pre>
 *
 * Option words count only unquoted, in any order after FILE. Values may be quoted and may use {@code $variables};
 * their checks then wait until run time. Codegen passes every value as a separate evaluated string
 * ({@link #toPairs()}), so a variable can never change the step's structure. {@code into} / {@code from} name
 * script variables and are emitted as identifiers, so they must be plain names.
 */
public final class DocStepSpec {

    public static final long MAX_WAIT_MS = 3_600_000L;

    private static final Pattern VAR_NAME = Pattern.compile("@?[A-Za-z_][A-Za-z0-9_]{0,63}");
    private static final Pattern CELL = Pattern.compile("\\$?[A-Za-z]{1,3}\\$?[0-9]{1,7}");
    private static final Pattern RANGE = Pattern.compile(CELL.pattern() + "(:" + CELL.pattern() + ")?");
    private static final Pattern PAGES = Pattern.compile("[0-9]{1,6}(-[0-9]{1,6})?");
    private static final Pattern SECRET_ONLY = Pattern.compile("\\$\\{secret:[^}\\s]+\\}");
    private static final Pattern DYN = Pattern.compile("\\$!?\\{?[A-Za-z_]");

    public String kind;
    public String verb;
    /** The document (excel / pdf); null for email. Raw source text. */
    public String file;
    /** Ordered (key, raw value) options; repeatable keys repeat. */
    public final List<String[]> opts = new ArrayList<String[]>();
    /** Variable that receives the result; null when the step has none. */
    public String into;
    /** {@code excel write … from VAR}: the variable holding the rows. */
    public String fromVar;

    private transient java.util.function.UnaryOperator<String> runTime = s -> s;

    /** Option name → repeatable, per kind + verb. Flags (no value) are listed in {@link #FLAGS}. */
    private static final Map<String, Map<String, Boolean>> OPTIONS = new LinkedHashMap<String, Map<String, Boolean>>();
    private static final List<String> FLAGS = Collections.singletonList("delete");

    static {
        opt("excel read", "sheet", false, "cell", false, "range", false, "table", false);
        opt("excel write", "sheet", false, "cell", false, "range", false, "table", false, "value", false);
        opt("pdf text", "pages", false);
        opt("pdf tables", "header", false, "skip", false, "index", false);
        opt("pdf fields");
        opt("email send", "to", true, "cc", true, "from", false, "subject", false, "body", false, "html", false,
                "attach", true, "server", false, "user", false, "password", false);
        opt("email receive", "server", false, "user", false, "password", false, "folder", false, "from", false,
                "to", false, "subject", false, "body", false, "attachment", false, "attachfile", false,
                "within", false, "saveto", false, "delete", false);
    }

    private static void opt(String kv, Object... spec) {
        Map<String, Boolean> m = new LinkedHashMap<String, Boolean>();
        for (int i = 0; i < spec.length; i += 2) m.put((String) spec[i], (Boolean) spec[i + 1]);
        OPTIONS.put(kv, m);
    }

    public static List<String> kinds() {
        return Arrays.asList("excel", "pdf", "email");
    }

    static List<String> verbs(String kind) {
        List<String> v = new ArrayList<String>();
        for (String k : OPTIONS.keySet()) if (k.startsWith(kind + " ")) v.add(k.substring(kind.length() + 1));
        return v;
    }

    /** Parse and check {@code <kind> <args>}. */
    public static DocStepSpec parse(String kind, String args) {
        return parse(kind, args, null);
    }

    /**
     * As {@link #parse(String, String)}; {@code runTime} maps a raw source value to the string the generated code
     * will hand over at run time (seleasy's escaping), so parse-time checks see what the run time will see.
     */
    public static DocStepSpec parse(String kind, String args, java.util.function.UnaryOperator<String> runTime) {
        if (!kinds().contains(kind)) throw new IllegalArgumentException("unknown document step kind " + kind);
        List<StreamStepSpec.Token> t = StreamStepSpec.tokenize(args == null ? "" : args);
        DocStepSpec s = new DocStepSpec();
        if (runTime != null) s.runTime = runTime;
        s.kind = kind;
        String vs = String.join("|", verbs(kind));
        if (t.isEmpty() || t.get(0).quoted) throw new IllegalArgumentException(kind + ": missing verb (" + vs + ")");
        s.verb = t.get(0).text.toLowerCase(Locale.ROOT);
        Map<String, Boolean> allowed = OPTIONS.get(kind + " " + s.verb);
        if (allowed == null) throw new IllegalArgumentException(kind + ": unknown verb '" + t.get(0).text + "' (" + vs + ")");
        String w = s.where();
        int i = 1;
        if (!"email".equals(kind)) {
            if (i >= t.size() || (!t.get(i).quoted && isWord(t.get(i).text, allowed))) {
                throw new IllegalArgumentException(w + ": missing file path");
            }
            s.file = t.get(i++).text;
        }
        while (i < t.size()) {
            StreamStepSpec.Token o = t.get(i);
            String k = o.quoted ? null : o.text.toLowerCase(Locale.ROOT);
            if (k == null) throw new IllegalArgumentException(w + ": unexpected value '" + o.text + "' (an option word is missing before it)");
            if ("into".equals(k) || ("from".equals(k) && "excel".equals(kind))) {
                if (i + 1 >= t.size()) throw new IllegalArgumentException(w + ": '" + k + "' needs a variable name");
                StreamStepSpec.Token v = t.get(i + 1);
                if (v.quoted || !VAR_NAME.matcher(v.text).matches()) {
                    throw new IllegalArgumentException(w + ": '" + k + "' needs a plain variable name (" + v.text + ")");
                }
                if ("into".equals(k)) {
                    if (s.into != null) throw new IllegalArgumentException(w + ": 'into' given twice");
                    s.into = v.text;
                } else {
                    if (s.fromVar != null || v.text.startsWith("@")) throw new IllegalArgumentException(w + ": 'from' needs one plain variable name");
                    s.fromVar = v.text;
                }
                i += 2;
                continue;
            }
            if (!allowed.containsKey(k)) throw new IllegalArgumentException(w + ": unknown option '" + o.text + "'");
            if (!allowed.get(k) && s.get(k) != null) throw new IllegalArgumentException(w + ": '" + k + "' given twice");
            if (FLAGS.contains(k)) {
                s.opts.add(new String[] {k, "true"});
                i++;
                continue;
            }
            if ("table".equals(k) && (i + 1 >= t.size() || (!t.get(i + 1).quoted && isWord(t.get(i + 1).text, allowed)))) {
                s.opts.add(new String[] {k, ""});   // the whole sheet
                i++;
                continue;
            }
            if (i + 1 >= t.size()) throw new IllegalArgumentException(w + ": '" + k + "' needs a value");
            s.opts.add(new String[] {k, t.get(i + 1).text});
            i += 2;
        }
        s.check(true);
        return s;
    }

    private static boolean isWord(String text, Map<String, Boolean> allowed) {
        String l = text.toLowerCase(Locale.ROOT);
        return allowed.containsKey(l) || "into".equals(l) || "from".equals(l);
    }

    String where() {
        return kind + " " + verb;
    }

    /** The first value of option {@code k}, or null. */
    public String get(String k) {
        for (String[] o : opts) if (o[0].equals(k)) return o[1];
        return null;
    }

    /** Every value of option {@code k}, in order. */
    public List<String> all(String k) {
        List<String> r = new ArrayList<String>();
        for (String[] o : opts) if (o[0].equals(k)) r.add(o[1]);
        return r;
    }

    public boolean has(String k) {
        return get(k) != null;
    }

    static boolean dyn(String v) {
        return v != null && DYN.matcher(v).find();
    }

    /**
     * Check the step. With {@code source} true (parse time) values holding a variable are skipped and the raw value
     * is mapped through the codegen escaping first; at run time every value is checked as given.
     */
    void check(boolean source) {
        String w = where();
        if (file != null && !(source && dyn(file)) && val(file, source).trim().isEmpty()) throw new IllegalArgumentException(w + ": empty file path");
        switch (kind + " " + verb) {
        case "excel read": {
            int n = (has("cell") ? 1 : 0) + (has("range") ? 1 : 0) + (has("table") ? 1 : 0);
            if (n != 1) throw new IllegalArgumentException(w + ": give exactly one of cell REF, range REF or table [REF]");
            if (into == null) throw new IllegalArgumentException(w + ": missing 'into VAR'");
            if (fromVar != null) throw new IllegalArgumentException(w + ": 'from' is for excel write");
            ref(w, "cell", get("cell"), CELL, source);
            ref(w, "range", get("range"), RANGE, source);
            if (has("table") && !get("table").isEmpty()) ref(w, "table", get("table"), RANGE, source);
            break;
        }
        case "excel write": {
            int n = (has("cell") ? 1 : 0) + (has("range") ? 1 : 0) + (has("table") ? 1 : 0);
            if (n != 1) throw new IllegalArgumentException(w + ": give exactly one of cell REF value TEXT, range REF from VAR or table REF from VAR");
            if (into != null) throw new IllegalArgumentException(w + ": 'into' is for excel read");
            if (has("cell")) {
                if (!has("value")) throw new IllegalArgumentException(w + ": cell needs 'value TEXT'");
                if (fromVar != null) throw new IllegalArgumentException(w + ": cell takes 'value TEXT', not 'from VAR'");
                ref(w, "cell", get("cell"), CELL, source);
            } else {
                if (has("value")) throw new IllegalArgumentException(w + ": 'value' is only for a single cell");
                if (fromVar == null && source) throw new IllegalArgumentException(w + ": " + (has("range") ? "range" : "table") + " needs 'from VAR'");
                String r = has("range") ? get("range") : get("table");
                if (r.isEmpty()) throw new IllegalArgumentException(w + ": table needs a start cell (A1)");
                ref(w, has("range") ? "range" : "table", r, RANGE, source);
            }
            break;
        }
        case "pdf text":
            needInto(w);
            if (has("pages") && !(source && dyn(get("pages")))) {
                String p = val(get("pages"), source).trim();
                if (!PAGES.matcher(p).matches()) throw new IllegalArgumentException(w + ": pages must be N or N-M (" + p + ")");
                String[] a = p.split("-");
                long from = Long.parseLong(a[0]), to = a.length > 1 ? Long.parseLong(a[1]) : from;
                if (from < 1 || to < from) throw new IllegalArgumentException(w + ": pages must be N or N-M with 1 <= N <= M (" + p + ")");
            }
            break;
        case "pdf tables":
            needInto(w);
            if (has("header") && !(source && dyn(get("header")))) {
                String h = val(get("header"), source).trim().toLowerCase(Locale.ROOT);
                if (!Arrays.asList("each", "first", "none").contains(h)) throw new IllegalArgumentException(w + ": header must be each, first or none (" + h + ")");
            }
            num(w, "skip", get("skip"), 0, 100_000, source);
            num(w, "index", get("index"), 0, 100_000, source);
            break;
        case "pdf fields":
            needInto(w);
            break;
        case "email send":
            if (fromVar != null || into != null) throw new IllegalArgumentException(w + ": takes no 'into' / 'from VAR'");
            if (!has("to")) throw new IllegalArgumentException(w + ": needs at least one 'to ADDR'");
            if (!has("body") && !has("html") && !has("subject")) throw new IllegalArgumentException(w + ": needs a subject, body or html");
            server(w, source, "smtp", "smtps");
            password(w, source);
            if ((has("user") || has("password")) && !has("server")) {
                throw new IllegalArgumentException(w + ": 'user' / 'password' need 'server' (without it the mailer from mail.properties is used, with its own credentials)");
            }
            break;
        case "email receive":
            if (!has("server")) throw new IllegalArgumentException(w + ": needs 'server imap://HOST:PORT' (or imaps, pop3, pop3s)");
            server(w, source, "imap", "imaps", "pop3", "pop3s");
            password(w, source);
            for (String k : Arrays.asList("from", "to", "subject", "body", "attachment")) {
                String v = get(k);
                if (v == null || (source && dyn(v))) continue;
                try {
                    Pattern.compile(val(v, source));
                } catch (PatternSyntaxException e) {
                    throw new IllegalArgumentException(w + ": '" + k + "' is not a valid regex: " + e.getDescription());
                }
            }
            num(w, "within", get("within"), 0, MAX_WAIT_MS, source);
            if (has("folder") && !(source && dyn(get("folder"))) && val(get("folder"), source).trim().isEmpty()) {
                throw new IllegalArgumentException(w + ": empty folder name");
            }
            break;
        default:
            throw new IllegalArgumentException(w + ": unknown verb");
        }
    }

    private String val(String v, boolean source) {
        return source ? runTime.apply(v) : v;
    }

    private void needInto(String w) {
        if (into == null) throw new IllegalArgumentException(w + ": missing 'into VAR'");
        if (fromVar != null) throw new IllegalArgumentException(w + ": 'from' is for excel write");
    }

    private void ref(String w, String what, String v, Pattern p, boolean source) {
        if (v == null || (source && dyn(v))) return;
        String r = val(v, source).trim();
        if (!p.matcher(r).matches()) {
            throw new IllegalArgumentException(w + ": " + what + " must be " + (p == CELL ? "a cell such as B3" : "a cell or range such as A1:C9") + " (" + r + ")");
        }
    }

    private void server(String w, boolean source, String... schemes) {
        String v = get("server");
        if (v == null || (source && dyn(v))) return;
        MailServer.parse(val(v, source), schemes);   // throws with the reason
    }

    /** Mail credentials come from Δ174 secret refs only: a literal password in a script is refused. */
    private void password(String w, boolean source) {
        String v = get("password");
        if (v == null || !source) return;
        if (!SECRET_ONLY.matcher(v.trim()).matches()) {
            throw new IllegalArgumentException(w + ": password must be a secret reference such as ${secret:MAIL_PASSWORD} (see Secret references)");
        }
    }

    private long num(String w, String what, String v, long min, long max, boolean source) {
        if (v == null || (source && dyn(v))) return -1;
        long n;
        try {
            n = Long.parseLong(val(v, source).trim());
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(w + ": " + what + " must be a number (" + v + ")");
        }
        if (n < min || n > max) throw new IllegalArgumentException(w + ": " + what + " must be " + min + ".." + max);
        return n;
    }

    /** (key, raw value) pairs for codegen, file first; repeatable keys repeat. */
    public List<String> toPairs() {
        List<String> p = new ArrayList<String>();
        if (file != null) {
            p.add("file");
            p.add(file);
        }
        for (String[] o : opts) {
            p.add(o[0]);
            p.add(o[1]);
        }
        return p;
    }

    /** Rebuild a step from evaluated pairs at run time ({@code into}/{@code from} are not needed there), and check it. */
    public static DocStepSpec fromPairs(String kind, String verb, String[] kv, boolean hasInput) {
        if (kv == null || kv.length % 2 != 0) throw new IllegalArgumentException(kind + " " + verb + ": bad arguments");
        DocStepSpec s = new DocStepSpec();
        s.kind = kind;
        s.verb = verb;
        Map<String, Boolean> allowed = OPTIONS.get(kind + " " + verb);
        if (allowed == null) throw new IllegalArgumentException(kind + " " + verb + ": unknown verb");
        for (int i = 0; i < kv.length; i += 2) {
            String k = kv[i], v = kv[i + 1] == null ? "" : kv[i + 1];
            if ("file".equals(k) && !"email".equals(kind)) s.file = v;
            else if (allowed.containsKey(k)) s.opts.add(new String[] {k, v});
            else throw new IllegalArgumentException(kind + " " + verb + ": unknown argument " + k);
        }
        if (!"email".equals(kind) && s.file == null) throw new IllegalArgumentException(kind + " " + verb + ": missing file path");
        // the run time hands results back itself; keep the source checks that depend on into/from satisfied
        if (Arrays.asList("excel read", "pdf text", "pdf tables", "pdf fields").contains(kind + " " + verb)) s.into = "_";
        if ("excel write".equals(kind + " " + verb) && hasInput) s.fromVar = "_";
        s.check(false);
        return s;
    }

    /** The step as seleasy source (round trip of {@link #parse}). */
    public String toCmd() {
        StringBuilder b = new StringBuilder(kind).append(' ').append(verb);
        if (file != null) b.append(' ').append(q(file));
        for (String[] o : opts) {
            b.append(' ').append(o[0]);
            if (FLAGS.contains(o[0])) continue;
            if ("table".equals(o[0]) && o[1].isEmpty()) continue;
            b.append(' ').append(q(o[1]));
        }
        if (fromVar != null) b.append(" from ").append(fromVar);
        if (into != null) b.append(" into ").append(into);
        return b.toString();
    }

    private static String q(String v) {
        return v.indexOf('"') >= 0 && v.indexOf('\'') < 0 && v.indexOf("\\\"") < 0 ? "'" + v + "'" : "\"" + v + "\"";
    }
}
