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
package com.gatf.selenium;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.logging.LoggingPreferences;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.executor.dataprovider.GatfTestDataProvider;
import com.gatf.executor.dataprovider.InlineValueTestDataProvider;

/** Δ232: a seleasy provider loop (getProviderTestDataMap) over config providers with enabled absent / true / false. */
class SeleniumProviderEnabledTest {

    /** The smallest concrete script: no browser, one session, the context's providers. */
    static final class Script extends SeleniumTest {
        Script(AcceptanceTestContext ctx) {
            super("no-such-file.sel", ctx, 0);
            addTest("s", "chrome");
            setSession(null, 0, false);
        }
        @Override public void close() { }
        @Override public SeleniumTest copy(AcceptanceTestContext ctx, int index) { return new Script(ctx); }
        @Override public List<SeleniumTestSession> execute(LoggingPreferences lp, String outPath) { return new ArrayList<>(); }
        List<Map<String, String>> rows(String name) { return getProviderTestDataMap(name); }
        void sessionRows(String name, List<Map<String, String>> rows) { setProviderTestDataMap(name, rows); }
    }

    private static GatfTestDataProvider inline(String name, Boolean enabled) {
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setProviderName(name);
        p.setProviderClass(InlineValueTestDataProvider.class.getName());
        p.setProviderProperties("v");
        p.setArgs(new String[] { name + "1" });
        if (enabled != null) p.setEnabled(enabled);
        return p;
    }

    @Test
    void loopsSeeAbsentAndTrueAndFailOnFalse() {
        AcceptanceTestContext ctx = new AcceptanceTestContext(new GatfExecutorConfig(), getClass().getClassLoader());
        GatfTestDataConfig cfg = new GatfTestDataConfig();
        cfg.setProviderTestDataList(new ArrayList<>(List.of(inline("absent", null), inline("on", true), inline("off", false))));
        ctx.handleTestDataSourcesAndHooks(cfg);
        Script s = new Script(ctx);

        assertThat(s.rows("absent")).containsExactly(Map.of("v", "absent1"));
        assertThat(s.rows("on")).containsExactly(Map.of("v", "on1"));
        assertThatThrownBy(() -> s.rows("off")).isInstanceOf(AssertionError.class).hasMessage("provider off is disabled");
        // names the config does not know (script-local providers, transient ones) are untouched
        assertThat(s.rows("unknown")).isNull();
        // a script-defined provider of the same name wins, as before, and is not "disabled"
        s.sessionRows("off", new ArrayList<>(List.of(Map.of("v", "mine"))));
        assertThat(s.rows("off")).containsExactly(Map.of("v", "mine"));
    }
}
