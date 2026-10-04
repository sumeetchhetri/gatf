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
package com.gatf.db.check;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.UnaryOperator;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.db.DbException;
import com.gatf.db.DbMask;
import com.gatf.db.DbProvider;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.dataprovider.SQLDatabaseTestDataSource;
import com.gatf.executor.dataprovider.TestDataSource;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ185: runs a test case's {@code dbAssertions}: after an API case's response is validated
 * ({@link #afterResponse}), or as the whole case for {@code caseType="db"} ({@link #runDbCase}, no HTTP call).
 * Every query goes through the data source's Δ184 {@link DbProvider}, read-only. Results go to
 * {@code TestCaseReport.dbChecks} (masked); a failure fails the case with {@code DbAssertionFailed} and the
 * expected-vs-actual rows in the error text.
 */
public final class DbAssertions {

    public static final String DB_CASE = "db";

    private static final Logger logger = LogManager.getLogger(DbAssertions.class.getSimpleName());

    private DbAssertions() {
    }

    public static boolean isDbCase(TestCase tc) {
        return tc != null && tc.getCaseType() != null && DB_CASE.equalsIgnoreCase(tc.getCaseType().trim());
    }

    public static boolean has(TestCase tc) {
        return tc != null && tc.getDbAssertions() != null && !tc.getDbAssertions().isEmpty();
    }

    /** Load-time checks, from {@code TestCase.validate}: the case type and every assertion's syntax. */
    public static void validate(TestCase tc) {
        if (tc.getCaseType() != null && !tc.getCaseType().trim().isEmpty() && !isDbCase(tc)) {
            throw new RuntimeException("Unknown caseType '" + tc.getCaseType() + "' for testcase (only \"db\" is defined)");
        }
        if (isDbCase(tc)) {
            if (!has(tc)) throw new RuntimeException("A caseType=\"db\" testcase needs at least one entry in dbAssertions");
            if (tc.getGrpc() != null || tc.getStream() != null || tc.getGraphql() != null || tc.isSoapBase()) {
                throw new RuntimeException("A caseType=\"db\" testcase makes no request: remove grpc/stream/graphql/soapBase");
            }
        }
        if (!has(tc)) return;
        if (tc.getGrpc() != null || tc.getStream() != null) {
            // those paths return before the response hook; refuse rather than let the checks be skipped silently
            throw new RuntimeException("dbAssertions are not supported on gRPC or WebSocket/SSE cases yet; use a separate caseType=\"db\" case");
        }
        for (int i = 0; i < tc.getDbAssertions().size(); i++) {
            DbAssertion a = tc.getDbAssertions().get(i);
            if (a == null) throw new RuntimeException("dbAssertions[" + i + "] is empty");
            try {
                a.validate();
            } catch (DbException e) {
                throw new RuntimeException("Invalid dbAssertions[" + i + "] for testcase: " + e.getMessage());
            }
        }
    }

    /** API cases: run the assertions against the response just validated. No-op without assertions. Never throws. */
    public static void afterResponse(AcceptanceTestContext context, TestCase tc, TestCaseReport report) {
        if (!has(tc)) return;
        try {
            if (TestStatus.Failed.status.equals(report.getStatus())) {
                List<Map<String, Object>> skipped = new ArrayList<>();
                for (DbAssertion a : tc.getDbAssertions()) {
                    Map<String, Object> m = new LinkedHashMap<>();
                    if (a.getName() != null) m.put("name", a.getName());
                    m.put("dataSource", a.getDataSource());
                    m.put("skipped", true);
                    m.put("message", "not run: the case had already failed");
                    skipped.add(m);
                }
                report.setDbChecks(skipped);
                return;
            }
            runAll(context, tc, report, report.getResponseContent());
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError) throw (VirtualMachineError) e;
            fail(tc, report, "db assertions: " + DbMask.mask(String.valueOf(e.getMessage())), ExceptionUtils.getStackTrace(e));
        }
    }

    /** {@code caseType="db"}: the assertions are the case; no HTTP call is made. */
    public static CompletableFuture<TestCaseReport> runDbCase(AcceptanceTestContext context, TestCase tc, TestCaseReport report, long start) {
        report.setTestCase(tc);
        report.setMethod("DB");
        List<String> names = new ArrayList<>();
        for (DbAssertion a : tc.getDbAssertions()) if (a != null && !names.contains(a.getDataSource())) names.add(a.getDataSource());
        report.setActualUrl("db:" + String.join(",", names));
        report.setUrl(report.getActualUrl());
        try {
            if (!tc.isExternalApi() && !tc.isDisablePreHooks() && tc.getPreWaitMs() != null && tc.getPreWaitMs() > 0) {
                Thread.sleep(tc.getPreWaitMs());
            }
            report.setStatus(TestStatus.Success.status);
            runAll(context, tc, report, null);
            if (!tc.isExternalApi() && !tc.isDisablePostHooks() && tc.getPostWaitMs() != null && tc.getPostWaitMs() > 0) {
                Thread.sleep(tc.getPostWaitMs());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            fail(tc, report, "interrupted", null);
        } catch (Throwable e) {
            if (e instanceof VirtualMachineError) throw (VirtualMachineError) e;
            report.setStatus(TestStatus.Failed.status);
            report.setFailureReason(TestFailureReason.Exception.status);
            report.setError(DbMask.mask(String.valueOf(e.getMessage())));
            report.setErrorText(DbMask.mask(ExceptionUtils.getStackTrace(e)));
            tc.setFailed(true);
        }
        report.setExecutionTime(System.currentTimeMillis() - start);
        return CompletableFuture.completedFuture(report);
    }

    /** Runs every assertion (all of them, so the report shows each); returns true when all passed. */
    static boolean runAll(AcceptanceTestContext context, TestCase tc, TestCaseReport report, String body) {
        UnaryOperator<String> templater = templater(context, tc);
        Function<String, Optional<Object>> fallback = SQLDatabaseTestDataSource.workflowBinds(context, tc);
        List<Map<String, Object>> out = new ArrayList<>();
        boolean all = true;
        for (DbAssertion a : tc.getDbAssertions()) {
            DbCheckResult r;
            try {
                DbExpect expect = a.validate();
                DbCheck check = DbCheck.builder(a.getDataSource(), a.getQuery(), expect)
                        .name(a.getName())
                        .target(a.getCollection())
                        .binds(DbBinds.of(a.getBinds(), body, templater, fallback))
                        .within(DbDuration.parse("within", a.getWithin()), DbDuration.parse("poll", a.getPoll()))
                        .showRows(a.getShowRows() == null ? -1 : a.getShowRows())
                        .templater(templater)
                        .build();
                r = check.run(provider(context, a.getDataSource()));
            } catch (DbException e) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("dataSource", a.getDataSource());
                m.put("passed", false);
                m.put("message", e.getMessage());
                out.add(m);
                all = false;
                fail(tc, report, "db " + a.getDataSource() + ": " + e.getMessage(), null);
                continue;
            }
            out.add(r.toMap());
            logger.info(r.summary());
            if (!r.passed) {
                all = false;
                fail(tc, report, r.summary(), r.detail());
            }
        }
        report.setDbChecks(out);
        return all;
    }

    /** The data source's provider; a {@code DbException} names what is wrong. */
    static DbProvider provider(AcceptanceTestContext context, String name) {
        TestDataSource ds = context == null ? null : context.getDSN(name);
        if (ds == null) throw new DbException("no data source named '" + name + "' (dataSourceList in the test data config)");
        DbProvider p = ds.getDbProvider();
        if (p == null) {
            throw new DbException("data source '" + name + "' (" + ds.getClass().getSimpleName()
                    + ") has no database provider: dbAssertions need a built-in SQL/Mongo data source or a DbProvider");
        }
        return p;
    }

    static UnaryOperator<String> templater(AcceptanceTestContext context, TestCase tc) {
        if (context == null || context.getWorkflowContextHandler() == null) return null;
        return s -> {
            if (s == null || s.indexOf('$') < 0) return s;
            String v = context.getWorkflowContextHandler().evaluateTemplate(tc, s, context);
            return v == null || v.isEmpty() ? s : v;
        };
    }

    static void fail(TestCase tc, TestCaseReport report, String message, String detail) {
        if (!TestStatus.Failed.status.equals(report.getStatus())) {
            report.setFailureReason(TestFailureReason.DbAssertionFailed.status);
        }
        report.setStatus(TestStatus.Failed.status);
        String prev = report.getError();
        report.setError(prev == null || prev.trim().isEmpty() ? message : prev + "; " + message);
        if (detail != null) {
            String et = report.getErrorText();
            report.setErrorText(et == null || et.trim().isEmpty() ? detail : et + "\n" + detail);
        }
        tc.setFailed(true);
    }
}
