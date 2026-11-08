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
package com.gatf.executor.dataprovider;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.xml.XmlMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.DataProviderAccessor;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;

/** Δ232: providers with enabled absent / true / false, through AcceptanceTestContext. */
class ProviderEnablementTest {

    private static GatfTestDataProvider inline(String name, Boolean enabled) {
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setProviderName(name);
        p.setProviderClass(InlineValueTestDataProvider.class.getName());
        p.setProviderProperties("v");
        p.setArgs(new String[] { name + "1", name + "2" });
        if (enabled != null) p.setEnabled(enabled);
        return p;
    }

    private static AcceptanceTestContext context(GatfTestDataProvider... provs) {
        AcceptanceTestContext ctx = new AcceptanceTestContext(new GatfExecutorConfig(), ProviderEnablementTest.class.getClassLoader());
        GatfTestDataConfig cfg = new GatfTestDataConfig();
        List<GatfTestDataProvider> list = new ArrayList<>(List.of(provs));
        cfg.setProviderTestDataList(list);
        ctx.handleTestDataSourcesAndHooks(cfg);
        return ctx;
    }

    @Test
    void absentTrueAndFalseThroughTheContext() {
        AcceptanceTestContext ctx = context(inline("absent", null), inline("on", true), inline("off", false));

        // absent: enabled, rows loaded (was: disabled, empty)
        assertThat(ctx.getProviderTestDataMap("absent")).containsExactly(Map.of("v", "absent1"), Map.of("v", "absent2"));
        assertThat(ctx.disabledProviderMessage("absent")).isNull();
        assertThatCode(() -> ctx.assertProviderEnabled("absent")).doesNotThrowAnyException();

        // true: unchanged
        assertThat(ctx.getProviderTestDataMap("on")).containsExactly(Map.of("v", "on1"), Map.of("v", "on2"));
        assertThat(ctx.disabledProviderMessage("on")).isNull();

        // false: still disabled, no rows, and a case that references it fails with the name
        assertThat(ctx.getProviderTestDataMap("off")).isEmpty();
        assertThat(ctx.disabledProviderMessage("off")).isEqualTo("provider off is disabled");
        assertThatThrownBy(() -> ctx.assertProviderEnabled("off")).isInstanceOf(AssertionError.class)
                .hasMessage("provider off is disabled");
        // the $_DPA_ accessor used by case templates fails the same way, with an Exception so Velocity wraps it
        // (verifier round 1: an AssertionError escaped Velocity and the executor, and the case lost its report)
        assertThatThrownBy(() -> new DataProviderAccessor(ctx, null).n("off").w(0).pv("v"))
                .isInstanceOf(IllegalStateException.class).hasMessage("provider off is disabled");
        assertThat(new DataProviderAccessor(ctx, null).n("absent").w(1).pv("v")).isEqualTo("absent2");

        // unknown names and no name are not "disabled" (the workflow-scenario fallback still handles them)
        assertThat(ctx.disabledProviderMessage("nope")).isNull();
        assertThat(ctx.disabledProviderMessage(null)).isNull();
        assertThatCode(() -> ctx.assertProviderEnabled("nope")).doesNotThrowAnyException();
    }

    @Test
    void jsonAndXmlConfigsReadAbsentAsEnabled() throws Exception {
        ObjectMapper om = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        assertThat(om.readValue("{\"providerName\":\"p\"}", GatfTestDataProvider.class).isEnabled()).isTrue();
        assertThat(om.readValue("{\"providerName\":\"p\",\"enabled\":true}", GatfTestDataProvider.class).isEnabled()).isTrue();
        assertThat(om.readValue("{\"providerName\":\"p\",\"enabled\":false}", GatfTestDataProvider.class).isEnabled()).isFalse();
        assertThat(om.readValue("{\"providerName\":\"p\",\"enabled\":null}", GatfTestDataProvider.class).isEnabled()).isTrue();

        XmlMapper xm = new XmlMapper();
        xm.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        String open = "<gatf-testdata-provider><providerName>p</providerName>";
        String close = "</gatf-testdata-provider>";
        assertThat(xm.readValue(open + close, GatfTestDataProvider.class).isEnabled()).isTrue();
        assertThat(xm.readValue(open + "<enabled>true</enabled>" + close, GatfTestDataProvider.class).isEnabled()).isTrue();
        assertThat(xm.readValue(open + "<enabled>false</enabled>" + close, GatfTestDataProvider.class).isEnabled()).isFalse();
    }

    @Test
    void failedReportCarriesTheMessage() {
        TestCase tc = new TestCase();
        tc.setName("c");
        tc.setSourcefileName("f.json");
        List<TestCaseReport> r = ProviderEnablement.failedReport(tc, ProviderEnablement.disabledMessage("off"));
        assertThat(r).hasSize(1);
        assertThat(r.get(0).getStatus()).isEqualTo(TestCaseReport.TestStatus.Failed.status);
        assertThat(r.get(0).getError()).isEqualTo("provider off is disabled");
        assertThat(r.get(0).getTestCase()).isSameAs(tc);
        assertThat(r.get(0).getNumberOfRuns()).isEqualTo(1);
        assertThat(ProviderEnablement.disabledMessage((GatfTestDataProvider) null)).isNull();
        assertThat(ProviderEnablement.isEnabled(null)).isTrue();
        assertThat(ProviderEnablement.isEnabled(Boolean.FALSE)).isFalse();
    }
}
