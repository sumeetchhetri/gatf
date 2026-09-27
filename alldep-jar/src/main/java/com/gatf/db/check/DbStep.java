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
package com.gatf.db.check;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import com.gatf.db.DbException;
import com.gatf.db.DbProvider;
import com.gatf.db.DbQuery;
import com.gatf.db.DbResult;
import com.gatf.executor.core.AcceptanceTestContext;

/**
 * Δ185: runtime of the seleasy {@code db} steps (see {@code DbCommand}). The generated script passes its context, the
 * query Base64-encoded (so no character changes on its way through generated Java, and it is never templated), its
 * {@code __db_binds__()} for {@code :name} markers and its {@code evaluate} for expected values. Both steps are
 * read-only, through the data source's Δ184 provider.
 */
public final class DbStep {

    private DbStep() {
    }

    /** The outcome of a {@code db query}: the rows (raw values, for the script) and a masked one-line summary. */
    public static final class Rows {
        public final List<Map<String, Object>> rows;
        public final String summary;

        Rows(List<Map<String, Object>> rows, String summary) {
            this.rows = rows;
            this.summary = summary;
        }
    }

    static String decode(String b64) {
        return new String(Base64.getDecoder().decode(b64), StandardCharsets.UTF_8);
    }

    /** {@code db query <dsn> <query> into <var>}: every row as a column → value map, in order. */
    public static Rows query(AcceptanceTestContext context, String dsn, String collection, String queryB64,
            Function<String, Optional<Object>> binds) {
        DbProvider p = DbAssertions.provider(context, dsn);
        String effect = DbCheck.sideEffect(decode(queryB64), collection);
        if (effect != null) throw new DbException("db query on " + dsn + " refused: " + effect);
        DbQuery.Builder q = DbQuery.of(decode(queryB64)).named(binds).strict(true).readOnly(true).maxRows(DbCheck.MAX_FETCH + 1);
        if (collection != null && !collection.isEmpty()) q.target(collection);
        DbResult r = p.query(q.build());
        if (r.size() > DbCheck.MAX_FETCH) {
            throw new DbException("db query on " + dsn + " returned more than " + DbCheck.MAX_FETCH + " rows; narrow it (WHERE, LIMIT)");
        }
        List<Map<String, Object>> out = new ArrayList<>(r.size());
        for (Map<String, Object> row : r.rows()) out.add(new LinkedHashMap<>(row));
        return new Rows(out, "db " + dsn + ": " + r.size() + " row(s) in " + r.durationMs() + " ms");
    }

    /**
     * {@code db assert ...}: throws (failing the step) with the expected-vs-actual rows when the expectations don't hold;
     * returns the result (its {@code summary()} goes to the trace).
     */
    public static DbCheckResult check(AcceptanceTestContext context, String dsn, String collection, String queryB64,
            Function<String, Optional<Object>> binds, UnaryOperator<String> eval, String rows, String[] columns,
            long withinMs, long pollMs) {
        DbExpect expect = DbExpect.parse(rows == null || rows.isEmpty() ? null : rows, columns == null ? null : Arrays.asList(columns));
        DbCheck check = DbCheck.builder(dsn, decode(queryB64), expect)
                .target(collection == null || collection.isEmpty() ? null : collection)
                .binds(binds)
                .within(withinMs, pollMs)
                .templater(eval)
                .build();
        DbCheckResult r = check.run(DbAssertions.provider(context, dsn));
        if (!r.passed) throw new DbException(r.summary() + "\n" + r.detail());
        return r;
    }
}
