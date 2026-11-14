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
package com.gatf.generator.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;

import org.junit.jupiter.api.Test;

/** Δ235: `gatf test --last-failed[=warned] [--from <report>]`. */
class TestCommandArgsLastFailedTest {

    static TestCommandArgs p(String... a) {
        return TestCommandArgs.parse(a, new File("."));
    }

    @Test
    void parsesTheFlagItsModeAndFrom() {
        assertThat(p("cfg.json").lastFailed).isNull();
        assertThat(p("cfg.json", "--last-failed").lastFailed).isEqualTo("failed");
        assertThat(p("--last-failed", "cfg.json").config).isEqualTo("cfg.json");   // a bare flag never eats the config
        assertThat(p("cfg.json", "--last-failed=warned").lastFailed).isEqualTo("warned");
        // the value only rides on '=': a config file named "warned" stays the config
        assertThat(p("--last-failed", "warned").config).isEqualTo("warned");
        assertThat(p("--last-failed", "warned").lastFailed).isEqualTo("failed");
        assertThat(p("cfg.json", "--last-failed=failed", "--from", "ci/gatf-junit.xml").from).isEqualTo("ci/gatf-junit.xml");
        assertThat(p("cfg.json", "--last-failed", "--from=out/r.json", "--grep", "users", "--shard", "1/2").grep).containsExactly("users");
        assertThat(TestCommandArgs.USAGE).contains("[--last-failed[=warned] [--from <gatf-results.json|gatf-junit.xml>]]");
    }

    @Test
    void rejectsABadModeAFromAloneAndRunsThatPlanTheirOwnSelection() {
        assertThatThrownBy(() -> p("cfg.json", "--last-failed=degraded")).hasMessageContaining("failed or warned");
        assertThatThrownBy(() -> p("cfg.json", "--from", "r.json")).hasMessageContaining("--from only applies with --last-failed");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--from", " ")).hasMessageContaining("--from needs a report file");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--from")).hasMessageContaining("needs a value");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--watch")).hasMessageContaining("--last-failed and --watch");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--matrix", "m.json")).hasMessageContaining("--last-failed and --matrix");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--changed", "main...HEAD")).hasMessageContaining("--last-failed and --changed");
        assertThatThrownBy(() -> p("cfg.json", "--last-failed", "--focus", "x")).hasMessageContaining("--last-failed and --focus");
    }
}
