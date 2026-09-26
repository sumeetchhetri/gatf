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

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;

/** Δ169: the {@code slo} block binds from XML and JSON executor configs; configs without it are unchanged. */
class SloConfigBindingTest {

    @Test
    void xml() throws Exception {
        GatfExecutorConfig c = WorkflowContextHandler.XOM.readValue("<gatf-execute-config><baseUrl>http://localhost:8081</baseUrl>"
                + "<slo><thresholds>p95 lt 300ms; error_rate &lt;= 1%; orders*: rps ge 50</thresholds><abortEarly>true</abortEarly>"
                + "<onMissing>ignore</onMissing></slo></gatf-execute-config>", GatfExecutorConfig.class);
        assertThat(c.getSlo().getThresholds()).isEqualTo("p95 lt 300ms; error_rate <= 1%; orders*: rps ge 50");
        assertThat(SloThreshold.parseAll(c.getSlo().getThresholds())).hasSize(3);
        assertThat(c.getSlo().isAbortEarly()).isTrue();
        assertThat(c.getSlo().ignoreMissing()).isTrue();
    }

    @Test
    void json() throws Exception {
        GatfExecutorConfig c = WorkflowContextHandler.OM.readValue("{\"baseUrl\":\"http://localhost:8081\",\"slo\":{\"thresholds\":\"p99 < 1s\"}}",
                GatfExecutorConfig.class);
        assertThat(c.getSlo().getThresholds()).isEqualTo("p99 < 1s");
        assertThat(c.getSlo().isAbortEarly()).isFalse();                   // opt-in
        assertThat(c.getSlo().ignoreMissing()).isFalse();                  // fail closed by default
    }

    @Test
    void absentMeansOffAndIsNotSerialised() throws Exception {
        GatfExecutorConfig c = WorkflowContextHandler.OM.readValue("{\"baseUrl\":\"http://localhost:8081\"}", GatfExecutorConfig.class);
        assertThat(c.getSlo()).isNull();
        assertThat(WorkflowContextHandler.OM.writeValueAsString(c)).doesNotContain("slo");
    }
}
