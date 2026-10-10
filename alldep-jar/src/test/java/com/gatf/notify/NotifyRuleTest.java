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
package com.gatf.notify;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.gatf.schedule.RunRecord;
import com.gatf.schedule.RunRecord.Status;

/** Δ198: the rule engine: fail, recover, always. */
class NotifyRuleTest {

    static RunRecord run(Status s) {
        RunRecord r = new RunRecord();
        r.id = "r-" + s;
        r.scheduleId = "nightly";
        r.status = s;
        return r;
    }

    @Test
    void classifiesFailedRecoveredAndPassed() {
        assertThat(NotifyRule.classify(run(Status.FAILED), null)).isEqualTo(NotifyRule.Event.FAILED);
        assertThat(NotifyRule.classify(run(Status.ERROR), run(Status.PASSED))).isEqualTo(NotifyRule.Event.FAILED);
        assertThat(NotifyRule.classify(run(Status.FAILED), run(Status.FAILED))).isEqualTo(NotifyRule.Event.FAILED);
        assertThat(NotifyRule.classify(run(Status.PASSED), run(Status.FAILED))).isEqualTo(NotifyRule.Event.RECOVERED);
        assertThat(NotifyRule.classify(run(Status.PASSED), run(Status.ERROR))).isEqualTo(NotifyRule.Event.RECOVERED);
        assertThat(NotifyRule.classify(run(Status.PASSED), run(Status.PASSED))).isEqualTo(NotifyRule.Event.PASSED);
        assertThat(NotifyRule.classify(run(Status.PASSED), null)).isEqualTo(NotifyRule.Event.PASSED);
    }

    @Test
    void unfinishedRunsAreNoEvent() {
        for (Status s : new Status[] { Status.SKIPPED, Status.QUEUED, Status.RUNNING, null }) {
            assertThat(NotifyRule.classify(run(s), run(Status.FAILED))).isNull();
        }
        assertThat(NotifyRule.classify(null, null)).isNull();
    }

    @Test
    void rulesPickTheirEvents() {
        assertThat(NotifyRule.any(List.of("fail"), NotifyRule.Event.FAILED)).isTrue();
        assertThat(NotifyRule.any(List.of("fail"), NotifyRule.Event.RECOVERED)).isFalse();
        assertThat(NotifyRule.any(List.of("recover"), NotifyRule.Event.RECOVERED)).isTrue();
        assertThat(NotifyRule.any(List.of("recover"), NotifyRule.Event.PASSED)).isFalse();
        assertThat(NotifyRule.any(List.of("recover"), NotifyRule.Event.FAILED)).isFalse();
        for (NotifyRule.Event e : NotifyRule.Event.values()) assertThat(NotifyRule.any(List.of("ALWAYS"), e)).isTrue();
        assertThat(NotifyRule.any(List.of("bogus"), NotifyRule.Event.FAILED)).isFalse();
        assertThat(NotifyRule.any(null, NotifyRule.Event.FAILED)).isFalse();
        assertThat(NotifyRule.any(List.of("fail", "recover"), null)).isFalse();
        assertThat(NotifyRule.parse(" Fail ")).isEqualTo(NotifyRule.FAIL);
    }
}
