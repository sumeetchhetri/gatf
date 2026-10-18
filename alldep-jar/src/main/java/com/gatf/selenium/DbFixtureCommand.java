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

import com.gatf.db.fixture.DbStepSpec;
import com.gatf.db.fixture.TableSpec;

/**
 * Δ201: {@code db seed|restore|teardown|snapshot|diff …}: database fixtures and row-level state diffs, see
 * {@link DbStepSpec} for the grammar and {@link com.gatf.db.fixture.DbSteps} for the run time.
 */
public class DbFixtureCommand extends Command {

    final DbStepSpec spec;

    DbFixtureCommand(String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        DbStepSpec s = null;
        try {
            s = DbStepSpec.parse(val);
        } catch (IllegalArgumentException e) {
            throwParseError(cmdDetails, e);
        }
        spec = s;
    }

    String toCmd() {
        return "db " + spec.toCmd();
    }

    String javacode() {
        return javacode(spec);
    }

    /**
     * {@code __traceAction__("db", DbSteps.run(get___cxt___(), this, verb, new String[]{...}))}. The data source and
     * the file go through {@code evaluate} (so {@code ${...}} works); table lists, names and the expectation were
     * checked at parse time and are passed as literals.
     */
    static String javacode(DbStepSpec spec) {
        StringBuilder b = new StringBuilder("__traceAction__(\"db\", com.gatf.db.fixture.DbSteps.run(get___cxt___(), __streamOwner__(), \"")
                .append(spec.verb).append("\", new String[]{");
        boolean first = true;
        if (spec.dsn != null) first = pair(b, first, "dsn", spec.dsn, true);
        if (spec.file != null) first = pair(b, first, "file", spec.file, true);
        if (spec.into != null) first = pair(b, first, "into", spec.into, false);
        if (!spec.tables.isEmpty()) first = pair(b, first, "tables", TableSpec.toSpec(spec.tables), false);
        if (spec.name != null) first = pair(b, first, "name", spec.name, false);
        if (spec.expect != null) pair(b, first, "expect", spec.expect.toSpec(), false);
        return b.append("}));\n").toString();
    }

    private static boolean pair(StringBuilder b, boolean first, String key, String value, boolean evaluate) {
        if (!first) b.append(", ");
        b.append('"').append(key).append("\", ");
        if (evaluate) b.append("evaluate(\"").append(esc(value)).append("\")");
        else b.append('"').append(esc(value)).append('"');
        return false;
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Database fixtures and state diffs: seed tables from .sql / .json / .csv files, reset them, and assert row-level changes (writes need allowWrites: true on the data source and are refused under a protected profile)",
            "\tdb seed {dsn} {file .sql|.json|.csv} [into {table}] [tables {t1[(key1+key2)]},...]",
            "\tdb restore {dsn} [tables {t1},...]",
            "\tdb teardown {dsn}",
            "\tdb snapshot {dsn} tables {t1[(key)]},... as {name}",
            "\tdb diff {name} expect {inserted|updated|deleted} {table} [==|>=|<=|>|<] {n}, ... | none",
            "Examples :-",
            "\tdb seed shopdb \"fixtures/orders.json\"",
            "\tdb snapshot shopdb tables orders,payments as before",
            "\tdb diff before expect inserted orders 1, updated payments 1",
            "\tdb restore shopdb",
            "\tdb teardown shopdb",
        };
    }
    /** Δ207: parse factory for `db seed|restore|teardown|snapshot|diff` (Δ201 DB fixtures + state diff) (moved from the Command.parse dispatch). */
    static Command parse(String cmd, Object[] cmdDetails, CommandState state) {
        return new DbFixtureCommand(state.unsanitize(cmd.substring(3).trim()), cmdDetails, state);
    }
}
