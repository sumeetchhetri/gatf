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
package com.gatf.selenium;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

import com.gatf.db.DbException;
import com.gatf.db.SqlKind;
import com.gatf.db.check.DbDuration;
import com.gatf.db.check.DbExpect;

/**
 * Δ185: read-only database steps.
 * <pre>
 * db query  {dsn} {sql}                     into {var}
 * db query  {dsn} {collection} {json}       into {var}
 * db assert {dsn} {sql}                     {check}+ [within {dur} [poll {dur}]]
 * db assert {dsn} {collection} {json}       {check}+ [within {dur} [poll {dur}]]
 * check := rows {op} {n} | column {col} {op} {value}
 * </pre>
 * The SQL (or Mongo filter / pipeline) is never templated: {@code :name} markers bind the script's variables through
 * {@code __db_binds__()}; it reaches the generated Java Base64-encoded inside {@code esc()}. Expected values accept
 * {@code ${…}} at run time. Runtime: {@link com.gatf.db.check.DbStep}.
 */
public class DbCommand extends Command {

    String text;
    boolean assertMode;
    String dsn;
    String collection = "";
    String query;
    String into;
    String rows = "";
    final List<String> columns = new ArrayList<String>();
    long withinMs, pollMs;

    DbCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        text = state.unsanitize(val.trim());
        String[] p = val.trim().split("[\t ]+");
        if (p.length < 3) {
            throwParseError(cmdDetails, new RuntimeException("db needs a sub-command, a data source and a query: db query|assert {dsn} {query} ..."));
        }
        String sub = p[0].toLowerCase(Locale.ROOT);
        if (!sub.equals("query") && !sub.equals("assert")) {
            throwParseError(cmdDetails, new RuntimeException("db: unknown sub-command '" + state.unsanitize(p[0]) + "' (query, assert)"));
        }
        assertMode = sub.equals("assert");
        dsn = unSantizedUnQuoted(p[1], state);
        int i = 2;
        String a = unq(p[2], state);
        String b = p.length > 3 ? unq(p[3], state).trim() : "";
        if (!a.trim().startsWith("{") && !a.trim().startsWith("[") && (b.startsWith("{") || b.startsWith("["))) {
            collection = a;
            query = b;
            i = 4;
            try {
                com.fasterxml.jackson.databind.JsonNode n = new com.fasterxml.jackson.databind.ObjectMapper().readTree(query);
                if (n == null || !(n.isObject() || n.isArray())) throw new IllegalArgumentException("not a JSON object or array");
            } catch (Exception e) {
                throwParseError(cmdDetails, new RuntimeException("db: the Mongo query must be a JSON filter object or pipeline array ("
                        + String.valueOf(e.getMessage()).split("\n")[0] + ")"));
            }
        } else {
            query = a;
            i = 3;
            if (query.trim().startsWith("{") || query.trim().startsWith("[")) {
                throwParseError(cmdDetails, new RuntimeException("db: a Mongo query needs the collection before it: db " + sub + " {dsn} {collection} {json} ..."));
            }
            SqlKind k = SqlKind.of(query);
            if (k != SqlKind.QUERY || SqlKind.isMultiStatement(query) || !SqlKind.isReadOnlySafe(query)) {
                throwParseError(cmdDetails, new RuntimeException("db: only a single read-only query is allowed (SELECT, WITH ... SELECT, VALUES); writes belong to data-source hooks"));
            }
            String fx = com.gatf.db.SqlSideEffects.find(query);
            if (fx != null) {
                throwParseError(cmdDetails, new RuntimeException("db: read-only steps don't call side-effecting functions (" + fx + ")"));
            }
        }
        if (!assertMode) {
            if (i + 2 != p.length || !p[i].equalsIgnoreCase("into")) {
                throwParseError(cmdDetails, new RuntimeException("db query: expected 'into {var}' after the query"));
            }
            into = unSantizedUnQuoted(p[i + 1], state);
            if (!into.matches("[A-Za-z_][A-Za-z0-9_]*")) {
                throwParseError(cmdDetails, new RuntimeException("db query: into needs a variable name"));
            }
            return;
        }
        while (i < p.length) {
            String kw = p[i].toLowerCase(Locale.ROOT);
            if (kw.equals("rows")) {
                if (!rows.isEmpty()) throwParseError(cmdDetails, new RuntimeException("db assert: rows given twice"));
                StringBuilder r = new StringBuilder();
                i++;
                while (i < p.length && r.length() < 32 && p[i].matches("(==|!=|>=|<=|>|<|=)?\\d*") && !p[i].isEmpty()) {
                    r.append(p[i]).append(' ');
                    boolean done = p[i].matches(".*\\d");
                    i++;
                    if (done) break;
                }
                rows = r.toString().trim();
                try {
                    DbExpect.rowCount(rows);
                } catch (DbException e) {
                    throwParseError(cmdDetails, new RuntimeException("db assert: " + e.getMessage()));
                }
            } else if (kw.equals("column")) {
                if (i + 3 >= p.length) throwParseError(cmdDetails, new RuntimeException("db assert: column needs {col} {op} {value}"));
                String col = unSantizedUnQuoted(p[i + 1], state);
                String op = p[i + 2];
                String rawVal = state.unsanitize(p[i + 3]).trim();
                String check = col + " " + op + " " + quote(rawVal);
                try {
                    DbExpect.column(check);
                } catch (DbException e) {
                    throwParseError(cmdDetails, new RuntimeException("db assert: " + e.getMessage()));
                }
                columns.add(check);
                i += 4;
            } else if (kw.equals("within")) {
                if (withinMs > 0) throwParseError(cmdDetails, new RuntimeException("db assert: within given twice"));
                if (i + 1 >= p.length) throwParseError(cmdDetails, new RuntimeException("db assert: within needs a duration"));
                withinMs = duration(cmdDetails, "within", p[i + 1]);
                i += 2;
                if (i < p.length && p[i].equalsIgnoreCase("poll")) {
                    if (i + 1 >= p.length) throwParseError(cmdDetails, new RuntimeException("db assert: poll needs a duration"));
                    pollMs = duration(cmdDetails, "poll", p[i + 1]);
                    i += 2;
                }
            } else {
                throwParseError(cmdDetails, new RuntimeException("db assert: unexpected '" + state.unsanitize(p[i])
                        + "' (rows {op} {n}, column {col} {op} {value}, within {dur} [poll {dur}])"));
            }
        }
        if (rows.isEmpty() && columns.isEmpty()) {
            throwParseError(cmdDetails, new RuntimeException("db assert: needs rows {op} {n} or column {col} {op} {value}"));
        }
    }

    /** Keeps a quoted value quoted (so {@code "null"} stays the text null) and normalises it to {@code '...'}. */
    private static String quote(String raw) {
        if (raw.length() >= 2 && (raw.charAt(0) == '"' || raw.charAt(0) == '\'') && raw.charAt(raw.length() - 1) == raw.charAt(0)) {
            String inner = raw.substring(1, raw.length() - 1);
            inner = raw.charAt(0) == '"' ? inner.replace("\\\"", "\"") : inner.replace("\\'", "'");
            return "'" + inner.replace("\\", "\\\\").replace("'", "\\'") + "'";
        }
        return raw;
    }

    /** A token as written, unquoted; inside the quotes an escaped quote of the same kind becomes the quote. */
    static String unq(String token, CommandState state) {
        String raw = state.unsanitize(token.trim());
        if (raw.length() >= 2 && (raw.charAt(0) == '"' || raw.charAt(0) == '\'') && raw.charAt(raw.length() - 1) == raw.charAt(0)) {
            String q = String.valueOf(raw.charAt(0));
            return raw.substring(1, raw.length() - 1).replace("\\" + q, q);
        }
        return raw;
    }

    private long duration(Object[] cmdDetails, String what, String v) {
        try {
            return DbDuration.parse(what, v);
        } catch (DbException e) {
            throwParseError(cmdDetails, new RuntimeException("db assert: " + e.getMessage()));
            return 0;
        }
    }

    String toCmd() {
        return "db " + text;
    }

    private static String b64(String s) {
        return Base64.getEncoder().encodeToString(s.getBytes(StandardCharsets.UTF_8));
    }

    private static String arr(List<String> l) {
        StringBuilder b = new StringBuilder("new String[] {");
        for (int i = 0; i < l.size(); i++) b.append(i == 0 ? "" : ", ").append('"').append(esc(l.get(i))).append('"');
        return b.append("}").toString();
    }

    String javacode() {
        StringBuilder b = new StringBuilder();
        String head = "(get___cxt___(), \"" + esc(dsn) + "\", \"" + esc(collection) + "\", \"" + esc(b64(query)) + "\", __db_binds__()";
        if (!assertMode) {
            String rv = state.varnamerandom();
            b.append("com.gatf.db.check.DbStep.Rows ").append(rv).append(" = com.gatf.db.check.DbStep.query").append(head).append(");\n");
            b.append("___add_var__(\"").append(esc(into)).append("\", ").append(rv).append(".rows);\n");
            b.append("__traceAction__(\"db\", ").append(rv).append(".summary);\n");
        } else {
            String lv = state.varnamerandom();
            b.append("__traceAction__(\"db\", com.gatf.db.check.DbStep.check").append(head).append(", ").append(lv)
                    .append(" -> evaluate(").append(lv).append("), \"").append(esc(rows)).append("\", ").append(arr(columns))
                    .append(", ").append(withinMs).append("L, ").append(pollMs).append("L).summary());\n");
        }
        return b.toString();
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Query or assert database rows on a configured data source (read-only; :name binds the script's variables)",
            "\tdb query {dsn} {sql} into {var}",
            "\tdb query {dsn} {collection} {json-filter|json-pipeline} into {var}",
            "\tdb assert {dsn} {sql} {rows op n}? {column col op value}* {within dur}? {poll dur}?",
            "\tdb assert {dsn} {collection} {json-filter|json-pipeline} {rows op n}? {column col op value}* {within dur}? {poll dur}?",
            "Examples :-",
            "\tdb query orders \"select id, status from orders where email = :email\" into order",
            "\tdb assert orders \"select status from orders where id = :orderId\" rows == 1 column status == \"PAID\"",
            "\tdb assert orders \"select * from outbox where order_id = :orderId\" rows >= 1 within 10s poll 500ms",
            "\tdb assert events audit '{\"orderId\": \":orderId\"}' rows == 1 column $.actor.name ~ \"adm.*\"",
        };
    }
    /** Δ207: parse factory for `db` (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new DbCommand(cmd.substring(3).trim(), cmdDetails, state);
    }
}
