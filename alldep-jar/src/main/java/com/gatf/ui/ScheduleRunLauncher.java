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

import java.util.ArrayList;
import java.util.function.Function;

import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfTestCaseExecutorUtil;
import com.gatf.executor.core.TestFilter;
import com.gatf.schedule.RunLauncher;
import com.gatf.schedule.RunRecord;
import com.gatf.schedule.ScheduleSpec;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.SeleniumTest.GatfRunTimeErrors;

/**
 * Δ197: runs a schedule's suite the way the console's Execute view does ({@code PUT /execute}): the same config lookup,
 * the same executor plugin, the same test filter, and the finished context handed to the console so Reports shows it.
 * A run that ends with failing tests or scripts is FAILED; any other exception is ERROR; otherwise PASSED. It shares
 * {@link RunGate} with the console: it waits while a console run is going, and the console waits for it.
 */
public class ScheduleRunLauncher implements RunLauncher {

    private final GatfConfigToolMojoInt mojo;
    private final Function<String, GatfPlugin> plugins;

    public ScheduleRunLauncher(GatfConfigToolMojoInt mojo, Function<String, GatfPlugin> plugins) {
        this.mojo = mojo;
        this.plugins = plugins;
    }

    /** How long a scheduled run waits for a console Execute run to end before it gives up (ERROR). */
    static long GATE_WAIT_MS = 2 * 3600 * 1000L, GATE_POLL_MS = 2000;

    @Override
    public Outcome launch(ScheduleSpec spec, RunRecord run) throws Exception {
        long until = System.currentTimeMillis() + GATE_WAIT_MS;
        while (!RunGate.tryEnter(RunGate.SCHEDULE)) {
            if (System.currentTimeMillis() > until) {
                throw new IllegalStateException("a console run kept the output folder busy for " + (GATE_WAIT_MS / 60000) + " min; not started");
            }
            Thread.sleep(GATE_POLL_MS);
        }
        // Δ198: with notifications on, the run uses the CLI's CI reporter (gatf-results.json, gatf-junit.xml in the out
        // folder), and its failed tests, profile and results files are captured here, while the gate still holds
        boolean report = com.gatf.notify.NotifyService.active();
        try {
            if (report) com.gatf.log.RunConsole.activate();
            return launchGated(spec);
        } finally {
            if (report) {
                try {
                    com.gatf.log.RunConsole.finish();
                } catch (RuntimeException e) {
                    // the CI files are a convenience for the notification; never let them change the run's outcome
                }
                ScheduleRunDetails.capture(run, mojo);
            }
            RunGate.exit(RunGate.SCHEDULE);
        }
    }

    private Outcome launchGated(ScheduleSpec spec) throws Exception {
        GatfExecutorConfig config = GatfConfigToolUtil.getGatfExecutorConfig(mojo, null, spec.config);
        TestFilter filter = TestFilter.fromQuery(spec.grep, spec.grepInvert, spec.tag);
        GatfPlugin executor = plugins.apply(spec.pluginType);
        try {
            TestFilter.activateForThread(filter);
            if ("executor-api".equals(spec.pluginType)) {
                executor.doExecute(config, new ArrayList<>(spec.files));
            } else {
                executor.doSeleniumTest(config, new ArrayList<>(spec.files));
            }
            return Outcome.passed();
        } catch (GatfRunTimeErrors e) {
            return Outcome.failed(e.getAll().size() + " seleasy script failure(s); see the run's report");
        } catch (GatfRunTimeError e) {
            return Outcome.failed("seleasy script failed: " + e.getMessage());
        } catch (RuntimeException e) {
            if (e.getMessage() != null && e.getMessage().endsWith("testcases have failed")) return Outcome.failed(e.getMessage());
            throw e;
        } finally {
            TestFilter.activateForThread(null);
            if (executor instanceof GatfTestCaseExecutorUtil) {
                mojo.setContext(((GatfTestCaseExecutorUtil) executor).getContext());
                mojo.setAuthTestCase(((GatfTestCaseExecutorUtil) executor).getAuthTestCase());
            }
            executor.shutdown();
        }
    }
}
