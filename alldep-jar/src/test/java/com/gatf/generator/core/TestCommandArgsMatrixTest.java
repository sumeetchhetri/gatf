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

/** Δ175: `gatf test --matrix <spec>`. */
class TestCommandArgsMatrixTest {

    @Test
    void parsesTheMatrixOption() {
        assertThat(TestCommandArgs.parse(new String[] { "cfg.json", "--matrix", "m.json", "--shard", "1/2" }, new File(".")).matrix).isEqualTo("m.json");
        assertThat(TestCommandArgs.parse(new String[] { "cfg.json", "--matrix=profiles=dev,qa;browsers=chrome" }, new File(".")).matrix)
                .isEqualTo("profiles=dev,qa;browsers=chrome");
        assertThat(TestCommandArgs.parse(new String[] { "cfg.json" }, new File(".")).matrix).isNull();
        assertThat(TestCommandArgs.USAGE).contains("[--matrix <spec.json|profiles=a,b;browsers=x,y>]");
    }

    @Test
    void rejectsAnEmptyMatrixAndMatrixWithWatch() {
        assertThatThrownBy(() -> TestCommandArgs.parse(new String[] { "cfg.json", "--matrix", " " }, new File("."))).hasMessageContaining("--matrix needs");
        assertThatThrownBy(() -> TestCommandArgs.parse(new String[] { "cfg.json", "--matrix" }, new File("."))).hasMessageContaining("needs a value");
        assertThatThrownBy(() -> TestCommandArgs.parse(new String[] { "cfg.json", "--matrix", "m.json", "--watch" }, new File(".")))
                .hasMessageContaining("--matrix and --watch");
    }
}
