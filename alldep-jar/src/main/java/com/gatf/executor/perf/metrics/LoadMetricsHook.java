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
package com.gatf.executor.perf.metrics;

import java.util.List;
import java.util.Map;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;

/**
 * Δ170: the one place the run calls into the metrics stream, around {@code PerfEngine.execute} in
 * {@code TestCaseExecutorUtil}. Off (a shared no-op session) unless {@code <loadMetrics>} is active or a
 * {@link LoadMetricsBus} listener is subscribed. Never throws.
 */
public final class LoadMetricsHook {

    private LoadMetricsHook() {}

    public static LoadMetrics.Session begin(AcceptanceTestContext context, TestCase tc) {
        try {
            LoadMetricsConfig cfg = context == null || context.getGatfExecutorConfig() == null ? null
                    : context.getGatfExecutorConfig().getLoadMetrics();
            if ((cfg == null || !cfg.active()) && !LoadMetricsBus.hasListeners()) return LoadMetrics.Session.NOOP;
            LoadMetrics.Case c = new LoadMetrics.Case();
            c.scenario = tc.getName();
            c.method = tc.getMethod();
            c.url = tc.getAurl() != null ? tc.getAurl() : tc.getUrl();
            if (tc.getPerfConfig() != null) {
                c.tool = tc.getPerfConfig().getType();
                c.users = tc.getPerfConfig().getConnections();
                c.targetRps = tc.getPerfConfig().getRate();
            }
            return LoadMetrics.begin(cfg, c, MetricsTransport.JDK, System::currentTimeMillis, System::getenv,
                    s -> System.err.println("[gatf] " + s));
        } catch (Throwable t) {
            return LoadMetrics.Session.NOOP;
        }
    }

    public static void end(LoadMetrics.Session session, TestCaseReport tcr) {
        if (session == null || !session.isActive()) return;
        List<Map<String, Object>> results = null;
        try {
            results = tcr == null ? null : tcr.getPerfResult();
        } catch (Throwable t) {
            // no results: the final points still say the case stopped
        }
        session.end(results);
    }
}
