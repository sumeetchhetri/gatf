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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.perf.PerfEngine;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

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
    public String description() {
        return "sends 20 requests per connection, one after another (training lab)";
    }

    @Override
    public void execute(AcceptanceTestContext context, TestCase tc, TestCaseReport tcr, boolean single) throws Exception {
        int total = Math.max(1, tc.getPerfConfig().getConnections()) * 20;
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        double[] latencies = new double[total];
        int errors = 0, non2xx = 0;
        long start = System.nanoTime();
        for (int i = 0; i < total; i++) {
            HttpRequest req = HttpRequest.newBuilder(URI.create(tc.getAurl())).method(tc.getMethod(), HttpRequest.BodyPublishers.noBody())
                    .timeout(Duration.ofSeconds(10)).build();
            long t0 = System.nanoTime();
            try {
                int code = http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode();
                if (code < 200 || code >= 400) non2xx++;
            } catch (java.io.IOException e) {
                errors++;
            }
            latencies[i] = (System.nanoTime() - t0) / 1e6;
        }
        double seconds = (System.nanoTime() - start) / 1e9;
        double[] sorted = latencies.clone();
        Arrays.sort(sorted);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("tool", name());
        result.put("url", tc.getAurl());
        result.put("total_requests", total);
        result.put("rps", round(total / seconds));
        result.put("lat_avg_ms", round(Arrays.stream(latencies).average().orElse(0)));
        result.put("lat_p50_ms", round(percentile(sorted, 50)));
        result.put("lat_p90_ms", round(percentile(sorted, 90)));
        result.put("lat_p99_ms", round(percentile(sorted, 99)));
        result.put("lat_max_ms", round(sorted[sorted.length - 1]));
        result.put("transport_errors", errors);
        result.put("non_2xx", non2xx);
        tcr.getPerfResult().add(result);

        tcr.setResponseContentType("text/plain");
        tcr.setResponseContent(total + " requests in " + round(seconds) + "s, " + errors + " errors, " + non2xx + " non-2xx");
        if (errors + non2xx == 0) {
            tcr.setStatus(TestStatus.Success.status);
        } else {
            tcr.setStatus(TestStatus.Failed.status);
            tcr.setErrorText((errors + non2xx) + " of " + total + " requests failed");
        }
    }

    /** Nearest-rank percentile of an ascending array. */
    static double percentile(double[] sorted, int p) {
        int rank = (int) Math.ceil(p / 100.0 * sorted.length);
        return sorted[Math.max(0, Math.min(sorted.length - 1, rank - 1))];
    }

    static double round(double v) {
        return Math.round(v * 100) / 100.0;
    }
}
