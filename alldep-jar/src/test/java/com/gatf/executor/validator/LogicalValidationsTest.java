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

import static org.assertj.core.api.Assertions.assertThat;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Δ231: {@link LogicalValidations}, the pure part (no context, no network). */
class LogicalValidationsTest {

    @Test
    void referencesCoverEveryVelocityForm() {
        assertThat(LogicalValidations.references("$a == \"1\" && $!b != '' && ${c} > 2 && $!{d_e} && $a == $f.size()"))
                .containsExactly("a", "b", "c", "d_e", "f");
        assertThat(LogicalValidations.references("$x-$y")).containsExactly("x", "y");
        assertThat(LogicalValidations.references("$total-1 == 9")).containsExactly("total");
        assertThat(LogicalValidations.references("$_DPA_.get('p')")).isEmpty();
        assertThat(LogicalValidations.references("1 == 2")).isEmpty();
        assertThat(LogicalValidations.references(null)).isEmpty();
    }

    @Test
    void theMessageKeepsTheOldPrefixAndAddsTheValues() {
        assertThat(LogicalValidations.failureMessage("1 == 2", Map.of())).isEqualTo("Logical Validation failed for (1 == 2)");
        Map<String, String> scope = new HashMap<>();
        scope.put("tok", "abc");
        assertThat(LogicalValidations.failureMessage("$tok == \"x\" && $missing", scope))
                .isEqualTo("Logical Validation failed for ($tok == \"x\" && $missing) with $tok = \"abc\", $missing = <unset>");
        assertThat(LogicalValidations.failureMessage("$tok", null)).endsWith("$tok = <unset>");
    }

    @Test
    void longValuesAreCut() {
        String v = "x".repeat(500);
        String m = LogicalValidations.failureMessage("$big == 1", Map.of("big", v));
        assertThat(m).contains("x".repeat(LogicalValidations.MAX_VALUE) + "…\"").doesNotContain("x".repeat(LogicalValidations.MAX_VALUE + 1));
    }

    @Test
    void onlyDataProviderRowsAreLeftToTheScenarioExecutor() {
        TestCase t = new TestCase();
        assertThat(t.getRepeatScenarios()).as("the model's default").isEmpty();
        assertThat(LogicalValidations.checkedByValidator(t)).isTrue();
        t.setRepeatScenarios(null);
        assertThat(LogicalValidations.checkedByValidator(t)).isTrue();
        t.setRepeatScenarioProviderName(" ");
        assertThat(LogicalValidations.checkedByValidator(t)).as("a blank provider name is no provider").isTrue();
        t.setRepeatScenarioProviderName("rows");
        assertThat(LogicalValidations.checkedByValidator(t)).as("numberOfExecutions > 1 binds no row: not checked").isFalse();
        t.setRepeatScenarioProviderName(null);
        t.setCurrentScenarioVariables(Map.of("r", "1"));
        assertThat(LogicalValidations.checkedByValidator(t)).isFalse();
        assertThat(LogicalValidations.checkedByValidator(new TestCase(t))).as("a row's copy").isFalse();
        assertThat(LogicalValidations.checkedByValidator(null)).isFalse();
    }

    private static TestCaseReport rep(String status) {
        TestCaseReport r = new TestCaseReport();
        r.setStatus(status);
        return r;
    }

    @Test
    void aDataProviderCaseIsReportedByItsFirstFailingRow() {
        TestCaseReport ok1 = rep("Success"), bad = rep("Failed"), ok2 = rep("Success"), skip = rep("Skipped");
        assertThat(LogicalValidations.consoleVerdict(List.of(bad, ok1))).isSameAs(bad);
        assertThat(LogicalValidations.consoleVerdict(List.of(ok1, bad, ok2))).isSameAs(bad);
        assertThat(LogicalValidations.consoleVerdict(List.of(ok1, ok2))).isSameAs(ok1);
        assertThat(LogicalValidations.consoleVerdict(List.of(skip, ok1))).isSameAs(skip);
        assertThat(LogicalValidations.consoleVerdict(Arrays.asList(null, bad))).isSameAs(bad);
        assertThat(LogicalValidations.consoleVerdict(List.of())).isNull();
        assertThat(LogicalValidations.consoleVerdict(null)).isNull();
    }

    @Test
    void aFailureIsAnAssertionError() {
        assertThat(new LogicalValidations.Failure("m")).isInstanceOf(AssertionError.class).hasMessage("m");
        assertThat(List.of(new LogicalValidations.Failure("m"))).hasSize(1);
    }
}
