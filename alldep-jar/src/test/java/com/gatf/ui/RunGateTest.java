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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

import com.gatf.schedule.ScheduleSpec;

/** Δ197: console runs and scheduled runs never share the output folder. */
class RunGateTest {

    @Test
    void oneOwnerAtATime() {
        assertThat(RunGate.tryEnter(RunGate.CONSOLE)).isTrue();
        try {
            assertThat(RunGate.tryEnter(RunGate.SCHEDULE)).isFalse();
            RunGate.exit(RunGate.SCHEDULE);   // not the owner: no effect
            assertThat(RunGate.owner()).isEqualTo(RunGate.CONSOLE);
        } finally {
            RunGate.exit(RunGate.CONSOLE);
        }
        assertThat(RunGate.owner()).isNull();
    }

    @Test
    void aScheduledRunWaitsForTheConsoleThenGivesUp() {
        long w = ScheduleRunLauncher.GATE_WAIT_MS, p = ScheduleRunLauncher.GATE_POLL_MS;
        ScheduleRunLauncher.GATE_WAIT_MS = 300;
        ScheduleRunLauncher.GATE_POLL_MS = 20;
        assertThat(RunGate.tryEnter(RunGate.CONSOLE)).isTrue();
        try {
            ScheduleSpec s = new ScheduleSpec();
            s.id = "x";
            assertThatThrownBy(() -> new ScheduleRunLauncher(null, t -> null).launch(s, null)).hasMessageContaining("console run");
            assertThat(RunGate.owner()).isEqualTo(RunGate.CONSOLE);
        } finally {
            RunGate.exit(RunGate.CONSOLE);
            ScheduleRunLauncher.GATE_WAIT_MS = w;
            ScheduleRunLauncher.GATE_POLL_MS = p;
        }
    }
}
