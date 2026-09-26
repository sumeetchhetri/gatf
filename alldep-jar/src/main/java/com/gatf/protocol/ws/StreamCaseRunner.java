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
package com.gatf.protocol.ws;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ166: the request-type branch for API cases with a {@code stream} block. {@code TestCaseExecutorUtil} delegates
 * here after it has built the request (URL with auth, headers, cookies); the case's report gets the transcript as
 * its response content, and a failed step fails the case with the transcript in the error text.
 */
public final class StreamCaseRunner {

    private StreamCaseRunner() {
    }

    public static CompletableFuture<TestCaseReport> run(HttpClient client, HttpRequest request, TestCase testCase,
            TestCaseReport report, long start, UnaryOperator<String> templater) {
        List<String[]> headers = new ArrayList<String[]>();
        for (Map.Entry<String, List<String>> e : request.headers().map().entrySet()) {
            for (String v : e.getValue()) headers.add(new String[] {e.getKey(), v});
        }
        StreamScript.Outcome o;
        if (testCase.getPerfConfig() != null && testCase.getPerfConfig().getType() != null
                && !testCase.getPerfConfig().getType().trim().isEmpty() && !testCase.getPerfConfig().getType().trim().equals("none")) {
            o = StreamScript.failed("a stream case can't be load-tested: remove perfConfig, or set its type to none");
        } else o = StreamScript.execute(client, request.uri().toString(), headers, testCase.getStream(),
                testCase.getName(), templater);
        report.setExecutionTime(System.currentTimeMillis() - start);
        if (o.statusCode > 0) report.setResponseStatusCode(o.statusCode);
        report.setResponseContentType("text/plain");
        report.setResponseContent(o.transcript);
        if (o.ok) {
            report.setStatus(TestStatus.Success.status);
        } else {
            report.setStatus(TestStatus.Failed.status);
            report.setFailureReason(TestFailureReason.Exception.status);
            report.setError(o.error);
            report.setErrorText(o.errorDetail != null ? o.errorDetail : o.error + "\n" + o.transcript);
            testCase.setFailed(true);
        }
        return CompletableFuture.completedFuture(report);
    }
}
