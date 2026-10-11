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
package com.example.training;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.perf.PerfEngine;
import com.gatf.executor.report.TestCaseReport;

/**
 * Training lab "Extending with plugins": a load engine that sends 20 requests per connection, one after another,
 * from the JVM. Selected with perfConfig type "sequential".
 */
public class SequentialEngine implements PerfEngine {

    @Override
    public String name() {
        return "sequential";
    }

    @Override
    public void execute(AcceptanceTestContext context, TestCase tc, TestCaseReport tcr, boolean single) throws Exception {
        // TODO 1: send connections x 20 requests to tc.getAurl() with java.net.http.HttpClient, timing each one
        // TODO 2: add one result map to tcr.getPerfResult() with total_requests, rps, lat_avg_ms, lat_p50_ms,
        //         lat_p90_ms, lat_p99_ms, lat_max_ms, transport_errors and non_2xx
        // TODO 3: set the report's status (TestStatus.Success.status or TestStatus.Failed.status) and response text
        throw new UnsupportedOperationException("SequentialEngine is not written yet");
    }
}
