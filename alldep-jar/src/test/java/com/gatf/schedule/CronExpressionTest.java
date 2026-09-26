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
package com.gatf.schedule;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/** Δ197: cron parsing and next-fire evaluation, including time zones and daylight saving. */
class CronExpressionTest {

    static final ZoneId UTC = ZoneId.of("UTC");

    static ZonedDateTime at(String iso, ZoneId z) {
        return java.time.LocalDateTime.parse(iso).atZone(z);
    }

    static String next(String cron, String afterIso, ZoneId z) {
        return CronExpression.parse(cron).next(at(afterIso, z)).get().toOffsetDateTime().toString();
    }

    static List<String> fires(String cron, String fromIso, ZoneId z, int n) {
        CronExpression c = CronExpression.parse(cron);
        ZonedDateTime t = at(fromIso, z);
        List<String> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            t = c.next(t).get();
            out.add(t.toOffsetDateTime().toString());
        }
        return out;
    }

    @Test
    void everyMinuteIsStrictlyAfter() {
        assertThat(next("* * * * *", "2026-11-16T10:15:00", UTC)).isEqualTo("2026-11-16T10:16Z");
        assertThat(next("* * * * *", "2026-11-16T10:15:59", UTC)).isEqualTo("2026-11-16T10:16Z");
    }

    @Test
    void listsRangesStepsAndNames() {
        assertThat(fires("*/20 9-10 * * MON-FRI", "2026-11-13T10:41:00", UTC, 4))   // Fri 13 Nov 2026
                .containsExactly("2026-11-16T09:00Z", "2026-11-16T09:20Z", "2026-11-16T09:40Z", "2026-11-16T10:00Z");
        assertThat(fires("0 0 1 jan,jul *", "2026-02-01T00:00:00", UTC, 2)).containsExactly("2026-07-01T00:00Z", "2027-01-01T00:00Z");
        assertThat(fires("5/15 * * * *", "2026-11-16T10:00:00", UTC, 4))
                .containsExactly("2026-11-16T10:05Z", "2026-11-16T10:20Z", "2026-11-16T10:35Z", "2026-11-16T10:50Z");
        assertThat(fires("0 12 * * 7", "2026-11-16T00:00:00", UTC, 1)).containsExactly("2026-11-22T12:00Z");   // 7 = Sunday
        assertThat(fires("0 12 * * 0", "2026-11-16T00:00:00", UTC, 1)).containsExactly("2026-11-22T12:00Z");
    }

    @Test
    void macros() {
        assertThat(next("@hourly", "2026-11-16T10:15:00", UTC)).isEqualTo("2026-11-16T11:00Z");
        assertThat(next("@daily", "2026-11-16T10:15:00", UTC)).isEqualTo("2026-11-17T00:00Z");
        assertThat(next("@weekly", "2026-11-16T10:15:00", UTC)).isEqualTo("2026-11-22T00:00Z");
        assertThat(next("@monthly", "2026-11-16T10:15:00", UTC)).isEqualTo("2026-12-01T00:00Z");
        assertThat(next("@yearly", "2026-11-16T10:15:00", UTC)).isEqualTo("2027-01-01T00:00Z");
    }

    @Test
    void bothDayFieldsRestrictedMeansEitherMatches() {
        // 13th of the month OR a Friday (Vixie semantics)
        assertThat(fires("0 0 13 * 5", "2026-11-01T00:00:00", UTC, 3))
                .containsExactly("2026-11-06T00:00Z", "2026-11-13T00:00Z", "2026-11-20T00:00Z");
        // a star day-of-month means only the weekday counts
        assertThat(fires("0 0 * * 5", "2026-11-01T00:00:00", UTC, 2)).containsExactly("2026-11-06T00:00Z", "2026-11-13T00:00Z");
    }

    @Test
    void leapDayAndShortMonths() {
        assertThat(next("0 0 29 2 *", "2026-03-01T00:00:00", UTC)).isEqualTo("2028-02-29T00:00Z");
        assertThat(fires("0 0 31 * *", "2026-11-16T00:00:00", UTC, 2)).containsExactly("2026-12-31T00:00Z", "2027-01-31T00:00Z");
    }

    @Test
    void timezoneIsHonoured() {
        ZoneId ist = ZoneId.of("Asia/Kolkata");
        assertThat(next("30 9 * * *", "2026-11-16T10:00:00", ist)).isEqualTo("2026-11-17T09:30+05:30");
    }

    @Test
    void springForwardGapFiresAtTheShiftedInstantOnce() {
        ZoneId ny = ZoneId.of("America/New_York");   // 2026-03-08 02:00 -> 03:00
        assertThat(fires("30 2 * * *", "2026-03-07T12:00:00", ny, 3))
                .containsExactly("2026-03-08T03:30-04:00", "2026-03-09T02:30-04:00", "2026-03-10T02:30-04:00");
        // every 30 minutes across the gap: no duplicate instants
        assertThat(fires("*/30 * * * *", "2026-03-08T01:00:00", ny, 4))
                .containsExactly("2026-03-08T01:30-05:00", "2026-03-08T03:00-04:00", "2026-03-08T03:30-04:00", "2026-03-08T04:00-04:00");
    }

    @Test
    void fallBackRepeatFiresOnce() {
        ZoneId ny = ZoneId.of("America/New_York");   // 2026-11-01 02:00 EDT -> 01:00 EST
        assertThat(fires("30 1 * * *", "2026-10-31T12:00:00", ny, 2)).containsExactly("2026-11-01T01:30-04:00", "2026-11-02T01:30-05:00");
        // starting inside the repeated hour (second pass) does not fire the first pass again
        ZonedDateTime secondPass = at("2026-11-01T01:10:00", ny).withLaterOffsetAtOverlap();
        assertThat(CronExpression.parse("30 1 * * *").next(secondPass).get().toOffsetDateTime().toString()).isEqualTo("2026-11-02T01:30-05:00");
    }

    @Test
    void badExpressionsNameTheProblem() {
        assertThatThrownBy(() -> CronExpression.parse("* * * *")).hasMessageContaining("has 4 fields");
        assertThatThrownBy(() -> CronExpression.parse("60 * * * *")).hasMessageContaining("minute").hasMessageContaining("out of range");
        assertThatThrownBy(() -> CronExpression.parse("* * * 13 *")).hasMessageContaining("month");
        assertThatThrownBy(() -> CronExpression.parse("*/0 * * * *")).hasMessageContaining("at least 1");
        assertThatThrownBy(() -> CronExpression.parse("5-1 * * * *")).hasMessageContaining("backwards");
        assertThatThrownBy(() -> CronExpression.parse("x * * * *")).hasMessageContaining("not a number");
        assertThatThrownBy(() -> CronExpression.parse("1,,2 * * * *")).hasMessageContaining("empty list item");
        assertThatThrownBy(() -> CronExpression.parse("@reboot")).hasMessageContaining("unknown cron macro");
        assertThatThrownBy(() -> CronExpression.parse("0 0 30 2 *")).hasMessageContaining("never fires");
        assertThatThrownBy(() -> CronExpression.parse("")).hasMessageContaining("empty");
        assertThatThrownBy(() -> CronExpression.parse("99999 * * * *")).hasMessageContaining("not a number");
    }

    @Test
    void questionMarkAndFeasibleOrCombos() {
        assertThat(next("0 0 ? * MON", "2026-11-16T10:00:00", UTC)).isEqualTo("2026-11-23T00:00Z");
        // 30 Feb never exists, but OR'd with Mondays it still fires
        assertThat(next("0 0 30 2 1", "2026-11-16T10:00:00", UTC)).isEqualTo("2027-02-01T00:00Z");
    }
}
