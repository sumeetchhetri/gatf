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
package com.gatf.db;

import java.util.Locale;
import java.util.Set;

/**
 * Δ185: known side-effecting functions that a SELECT can call. Some databases (H2) ignore
 * {@code Connection.setReadOnly}, and a rolled-back transaction does not undo a sequence step or a written file, so
 * read-only assertions refuse these by name (outside strings and comments): sequence steps ({@code nextval},
 * {@code setval}, {@code NEXT VALUE FOR}), file and script I/O, large-object import/export, backend control. This is
 * a deny-list of the common cases, not a proof of purity: point assertions at a read-only database user for that.
 */
public final class SqlSideEffects {

    static final Set<String> WORDS = Set.of(
            "nextval", "setval", "file_write", "csvwrite", "link_schema", "runscript", "lo_import", "lo_export",
            "lo_unlink", "pg_write_file", "pg_file_write", "pg_terminate_backend", "pg_cancel_backend", "pg_reload_conf",
            "pg_rotate_logfile", "pg_advisory_lock", "pg_advisory_xact_lock", "dblink_exec", "xp_cmdshell", "sys_exec",
            "sys_eval", "dbms_pipe", "utl_file", "utl_http", "load_extension");

    private SqlSideEffects() {
    }

    /** The first side-effecting function or {@code NEXT VALUE FOR} in {@code sql}, or null when there is none. */
    public static String find(String sql) {
        if (sql == null) return null;
        int n = sql.length();
        int i = 0;
        String prev = null, prev2 = null;
        while (i < n) {
            int j = SqlLexer.skipNonCode(sql, i);
            if (j != i) { i = j; continue; }
            char c = sql.charAt(i);
            if (SqlLexer.isIdentStart(c)) {
                int k = i;
                while (k < n && SqlLexer.isIdentPart(sql.charAt(k))) k++;
                String w = sql.substring(i, k).toLowerCase(Locale.ROOT);
                if (WORDS.contains(w)) {
                    int m = k;
                    while (m < n && Character.isWhitespace(sql.charAt(m))) m++;
                    // a call (name followed by "("), or Oracle's seq.nextval; a column of that name is fine
                    if (w.equals("nextval") || (m < n && sql.charAt(m) == '(')) return w;
                }
                if (w.equals("for") && "value".equals(prev) && "next".equals(prev2)) return "next value for";
                prev2 = prev;
                prev = w;
                i = k;
                continue;
            }
            if (!Character.isWhitespace(c)) { prev = null; prev2 = null; }
            i++;
        }
        return null;
    }
}
