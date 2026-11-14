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

/** Δ236: `gatf test --shuffle [seed]`. */
class ShuffleArgsTest {

    private static TestCommandArgs parse(String... args) {
        return TestCommandArgs.parse(args, new File("."));
    }

    @Test
    void bareShuffleTakesNoValueSoTheConfigIsNotSwallowed() {
        TestCommandArgs a = parse("--shuffle", "cfg.xml");
        assertThat(a.shuffle).isTrue();
        assertThat(a.shuffleSeed).isNull();
        assertThat(a.config).isEqualTo("cfg.xml");
        assertThat(parse("cfg.xml", "--shuffle").shuffle).isTrue();
    }

    @Test
    void aSeedInEitherForm() {
        assertThat(parse("cfg.xml", "--shuffle", "1234").shuffleSeed).isEqualTo(1234L);
        assertThat(parse("cfg.xml", "--shuffle=99").shuffleSeed).isEqualTo(99L);
        assertThat(parse("--shuffle", "7", "cfg.xml", "--workers", "2").shuffleSeed).isEqualTo(7L);
        assertThat(parse("cfg.xml").shuffle).isFalse();
    }

    @Test
    void aBadSeedIsAnError() {
        assertThatThrownBy(() -> parse("cfg.xml", "--shuffle=abc")).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("--shuffle");
        assertThatThrownBy(() -> parse("cfg.xml", "--shuffle=")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void childRunsGetThePrintedSeed() {
        assertThat(TestCommandArgs.pinShuffle(new String[] { "test", "cfg.xml", "--shuffle", "--watch" }, 42L))
                .containsExactly("test", "cfg.xml", "--shuffle=42", "--watch");
        assertThat(TestCommandArgs.pinShuffle(new String[] { "test", "--shuffle", "5", "cfg.xml" }, 5L)).containsExactly("test", "--shuffle=5", "cfg.xml");
        assertThat(TestCommandArgs.pinShuffle(new String[] { "test", "--shuffle=5" }, 5L)).containsExactly("test", "--shuffle=5");
        assertThat(TestCommandArgs.USAGE).contains("[--shuffle [seed]]");
    }
}
