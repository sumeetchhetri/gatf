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
package com.gatf.executor.validator;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;
import com.gatf.secret.Redactor;

/**
 * Δ231: when a case's {@code logicalValidations} are checked, and what a failure says.
 * <ul>
 *  <li>The response validator checks them for every case without a data provider (a provider row is checked by the
 *  scenario executor, with the row's values). It used to key this on {@code repeatScenarios == null}: the executor
 *  resets that to null for a case without a provider (since Δ240e: and without inline rows), but a case run outside it (unit-level, the auth case) keeps the
 *  model's default empty list and skipped the check.</li>
 *  <li>A failure names the expression and the value of each variable it references, masked by {@link Redactor}.</li>
 *  <li>A data-provider case reaches the console summary (and so {@code gatf-junit.xml} / {@code gatf-results.json}) as
 *  one test: {@link #consoleVerdict} picks the row that decides it.</li>
 * </ul>
 */
public final class LogicalValidations {

    /** Longest value shown in a failure message; longer values are cut with "…". */
    static final int MAX_VALUE = 120;

    /** {@code $name}, {@code $!name}, {@code ${name}}, {@code $!{name}}: the root variable name. */
    private static final Pattern REF = Pattern.compile("\\$!?\\{?([A-Za-z_][A-Za-z0-9_]*)");

    private LogicalValidations() {}

    /** A false logical validation (an {@link AssertionError}, so existing handlers report it as a node validation failure). */
    public static final class Failure extends AssertionError {
        private static final long serialVersionUID = 1L;
        public Failure(String message) { super(message); }
    }

    /**
     * True when the response validator checks this case's logical validations itself: a case with no data provider
     * and no bound row. A provider row is checked by the scenario executor, with the row's values. A provider case run
     * with {@code numberOfExecutions} above 1 binds no row, so its expressions (which usually read row variables) are
     * not checked, as before Δ231.
     */
    public static boolean checkedByValidator(TestCase testCase) {
        return testCase != null && testCase.getCurrentScenarioVariables() == null
                && (testCase.getRepeatScenarioProviderName() == null || testCase.getRepeatScenarioProviderName().trim().isEmpty());
    }

    /**
     * The row report a data-provider case is reported to the console with: the first row that neither passed nor was
     * skipped, else the first row. Rows share one title, so each reported on its own read as retries of one test,
     * and a failing row followed by a passing one counted as a flaky pass. Null for no rows.
     */
    public static TestCaseReport consoleVerdict(List<TestCaseReport> rows) {
        if (rows == null || rows.isEmpty()) return null;
        for (TestCaseReport r : rows) {
            if (r != null && !TestStatus.Success.status.equals(r.getStatus()) && !TestStatus.Skipped.status.equals(r.getStatus())) return r;
        }
        return rows.get(0);
    }

    /** Root variable names referenced by {@code expression}, in order, without duplicates and without GATF internals. */
    public static List<String> references(String expression) {
        Set<String> names = new LinkedHashSet<String>();
        if (expression != null) {
            Matcher m = REF.matcher(expression);
            while (m.find()) {
                String n = m.group(1);
                if (!n.startsWith("_DPA_")) names.add(n);
            }
        }
        return new ArrayList<String>(names);
    }

    /**
     * The failure message: {@code Logical Validation failed for (<expr>)} (the pre-Δ231 text, kept as the prefix),
     * then {@code with $a = "1", $b = <unset>} for every referenced variable. The whole message is masked.
     */
    public static String failureMessage(String expression, Map<String, String> scope) {
        StringBuilder b = new StringBuilder("Logical Validation failed for (").append(expression).append(")");
        List<String> refs = references(expression);
        if (!refs.isEmpty()) {
            b.append(" with ");
            for (int i = 0; i < refs.size(); i++) {
                String n = refs.get(i);
                if (i > 0) b.append(", ");
                b.append('$').append(n).append(" = ");
                String v = scope == null ? null : scope.get(n);
                if (v == null) {
                    b.append("<unset>");
                } else {
                    v = Redactor.mask(v);   // before the cut, so no secret fragment survives it
                    b.append('"').append(v.length() > MAX_VALUE ? v.substring(0, MAX_VALUE) + "…" : v).append('"');
                }
            }
        }
        return Redactor.mask(b.toString());
    }
}
