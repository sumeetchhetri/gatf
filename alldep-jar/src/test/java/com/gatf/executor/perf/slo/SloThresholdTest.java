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
package com.gatf.executor.perf.slo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.gatf.executor.perf.slo.SloThreshold.Metric;
import com.gatf.executor.perf.slo.SloThreshold.Op;

/** Δ169: threshold grammar, units and scopes. */
class SloThresholdTest {

    @Test
    void latencyUnitsAreNormalisedToMs() {
        assertThat(SloThreshold.parse("p95 < 300ms").limit).isEqualTo(300d);
        assertThat(SloThreshold.parse("p95<300").limit).isEqualTo(300d);
        assertThat(SloThreshold.parse("p99 <= 1.5s").limit).isEqualTo(1500d);
        assertThat(SloThreshold.parse("max < 800us").limit).isEqualTo(0.8d);
        SloThreshold t = SloThreshold.parse("  median >= 2ms ");
        assertThat(t.metric).isEqualTo(Metric.P50);
        assertThat(t.op).isEqualTo(Op.GE);
        assertThat(t.scope).isNull();
        assertThat(t.text).isEqualTo("median >= 2ms");
    }

    @Test
    void rateCountAndThroughput() {
        assertThat(SloThreshold.parse("error_rate <= 1%").limit).isEqualTo(0.01d);
        assertThat(SloThreshold.parse("error_rate < 0.005").limit).isEqualTo(0.005d);
        assertThat(SloThreshold.parse("errors < 10").metric).isEqualTo(Metric.ERRORS);
        assertThat(SloThreshold.parse("rps >= 200").limit).isEqualTo(200d);
        assertThat(SloThreshold.parse("throughput > 50rps").metric).isEqualTo(Metric.RPS);
        assertThat(SloThreshold.parse("rps > 50/s").limit).isEqualTo(50d);
    }

    @Test
    void wordOperatorsForXml() {
        assertThat(SloThreshold.parse("p95 lt 300ms").op).isEqualTo(Op.LT);
        assertThat(SloThreshold.parse("p95 LE 300ms").op).isEqualTo(Op.LE);
        assertThat(SloThreshold.parse("rps gt 1").op).isEqualTo(Op.GT);
        assertThat(SloThreshold.parse("rps ge 1").op).isEqualTo(Op.GE);
        assertThatThrownBy(() -> SloThreshold.parse("p95lt300")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void scopesAreCaseGlobsAndMayContainColons() {
        SloThreshold t = SloThreshold.parse("login*: p99 < 1s");
        assertThat(t.scope).isEqualTo("login*");
        assertThat(t.matches("login-user")).isTrue();
        assertThat(t.matches("logout")).isFalse();
        assertThat(t.matches(null)).isFalse();
        SloThreshold u = SloThreshold.parse("GET http://h:8080/a?: p95 < 10");
        assertThat(u.scope).isEqualTo("GET http://h:8080/a?");
        assertThat(u.matches("GET http://h:8080/ab")).isTrue();
        assertThat(SloThreshold.parse("a.b: p95 < 1").matches("aXb")).isFalse();   // regex metacharacters are literal
        assertThat(SloThreshold.parse("p95 < 1").matches(null)).isTrue();          // global
    }

    @Test
    void badInputIsRejectedWithAReadableMessage() {
        assertThatThrownBy(() -> SloThreshold.parse("p42 < 3")).hasMessageContaining("unknown metric 'p42'");
        assertThatThrownBy(() -> SloThreshold.parse("p95 < 3%")).hasMessageContaining("unit '%'");
        assertThatThrownBy(() -> SloThreshold.parse("error_rate < 5")).hasMessageContaining("0..1");
        assertThatThrownBy(() -> SloThreshold.parse("errors < 5ms")).hasMessageContaining("unit 'ms'");
        assertThatThrownBy(() -> SloThreshold.parse("p95 = 3")).hasMessageContaining("expected");
        assertThatThrownBy(() -> SloThreshold.parse(": p95 < 3")).hasMessageContaining("empty scope");
        assertThatThrownBy(() -> SloThreshold.parse(" ")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SloThreshold.parse("p95 < -3")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parseAllSplitsAndReportsEveryBadEntry() {
        List<SloThreshold> ts = SloThreshold.parseAll("p95 < 300ms; error_rate <= 1%,\n rps >= 10\n\n");
        assertThat(ts).extracting(t -> t.metric).containsExactly(Metric.P95, Metric.ERROR_RATE, Metric.RPS);
        assertThat(SloThreshold.parseAll(null)).isEmpty();
        assertThat(SloThreshold.parseAll("  ")).isEmpty();
        assertThatThrownBy(() -> SloThreshold.parseAll("p95 < 1; bogus; p99 ? 2"))
                .hasMessageContaining("'bogus'").hasMessageContaining("'p99 ? 2'");
    }

    @Test
    void limitText() {
        assertThat(SloThreshold.parse("p95 < 1.5s").limitText()).isEqualTo("1500ms");
        assertThat(SloThreshold.parse("error_rate < 0.5%").limitText()).isEqualTo("0.5%");
        assertThat(SloThreshold.parse("rps > 12.25").limitText()).isEqualTo("12.25 rps");
        assertThat(SloThreshold.parse("p95 < 1us").limitText()).isEqualTo("0.001ms");
        assertThat(SloThreshold.parse("p95 < 0.1us").limitText()).isEqualTo("0.0001ms");
    }
}
