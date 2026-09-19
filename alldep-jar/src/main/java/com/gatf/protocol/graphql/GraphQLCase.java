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
package com.gatf.protocol.graphql;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.UnaryOperator;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestStatus;

/**
 * Δ164: the API-case side of the {@code graphql} request type. The executor calls it at four points, one line each:
 * <ol>
 * <li>{@link #render} where the case's variables are resolved (WorkflowContextHandler): the body goes into the
 * case's actual content;</li>
 * <li>{@link #prepare} at the start of the request build: POST only, JSON headers;</li>
 * <li>{@link #sendAsync} in place of the plain send: schema check and persisted-query retry;</li>
 * <li>{@link #check} after the response validators: GraphQL errors and {@code dataNodes}.</li>
 * </ol>
 */
public final class GraphQLCase {

    /** The report's failureReason for GraphQL failures. */
    public static final String FAILURE_REASON = "GraphQLError";

    private GraphQLCase() {
    }

    /**
     * True when the case is a GraphQL case: it has a {@code graphql} element with something in it. An empty element
     * (a form that touched and cleared the section, {@code <graphql/>}) leaves the case an ordinary HTTP case.
     */
    public static boolean active(TestCase tc) {
        return tc != null && tc.getGraphql() != null && !tc.getGraphql().isBlank();
    }

    /** Builds the request body with variables templated per value, and resolves {@code dataNodes}. */
    public static void render(TestCase tc, UnaryOperator<String> templater) {
        GraphQLSpec s = tc.getGraphql();
        UnaryOperator<String> t = templater == null ? UnaryOperator.identity() : templater;
        GraphQLBody.Bodies b = GraphQLBody.build(s, t);
        s.firstBody = b.first;
        s.fullBody = b.full;
        s.sensitiveValues = GraphQLVariables.sensitiveValues(b.variables);
        if (s.getDataNodes() != null) {
            List<String> r = new ArrayList<String>();
            for (String n : s.getDataNodes()) r.add(n == null ? null : t.apply(n));
            s.resolvedDataNodes = r;
        }
        tc.setAcontent(b.first);
    }

    /**
     * Before the request is built: GraphQL cases are POSTs; the body is rendered here when the case did not go through
     * variable resolution (direct runs); JSON {@code Content-Type} / {@code Accept} are added unless the case sets them.
     */
    public static void prepare(TestCase tc) {
        if (tc.getMethod() == null || !tc.getMethod().trim().equalsIgnoreCase("POST")) {
            throw new IllegalArgumentException("graphql cases are sent with method POST (the case has " + tc.getMethod() + ")");
        }
        if (tc.getPerfConfig() != null && tc.getPerfConfig().getType() != null && !tc.getPerfConfig().getType().trim().isEmpty()
                && !tc.getPerfConfig().getType().trim().equals("none")) {
            // the load engines send the case's content and do not check GraphQL errors: refuse rather than send empty POSTs
            throw new IllegalArgumentException("graphql cases cannot run under a load engine yet (perfConfig.type " + tc.getPerfConfig().getType().trim()
                    + "): remove perfConfig, or load-test a plain case whose content is the GraphQL JSON body");
        }
        tc.getGraphql().retried = false;   // per execution: a reused case object starts clean
        tc.getGraphql().schemaFindings = null;
        if (tc.getGraphql().firstBody == null || tc.getAcontent() == null || tc.getAcontent().trim().isEmpty()) {
            render(tc, null);
        }
        if (tc.getHeaders() == null) tc.setHeaders(new HashMap<String, String>());
        putIfAbsent(tc.getHeaders(), "Content-Type", "application/json");
        putIfAbsent(tc.getHeaders(), "Accept", "application/json");
    }

    private static void putIfAbsent(Map<String, String> h, String name, String value) {
        for (String k : h.keySet()) if (k.equalsIgnoreCase(name)) return;
        h.put(name, value);
    }

    public static CompletableFuture<HttpResponse<byte[]>> sendAsync(HttpClient client, HttpRequest request, TestCase tc, Object runKey) {
        return GraphQLHttp.sendAsync(client, request, tc.getGraphql(), runKey);
    }

    /** After the response validators: fails the report on GraphQL errors, schema findings or {@code dataNodes}. */
    public static void check(TestCase tc, TestCaseReport rep) {
        GraphQLSpec s = tc.getGraphql();
        if (s.retried && s.fullBody != null) rep.setRequestContent(s.fullBody);
        List<String> failures = new ArrayList<String>();
        if (s.schemaFindings != null) failures.addAll(s.schemaFindings);
        GraphQLResponse r = GraphQLResponse.parse(rep.getResponseContent());
        failures.addAll(GraphQLAssertions.check(r, s.isExpectErrors(), s.getErrorsContain(),
                s.resolvedDataNodes != null ? s.resolvedDataNodes : s.getDataNodes()));
        if (!failures.isEmpty()) {
            fail(tc, rep, String.join("; ", failures), r.hasErrors() ? "GraphQL errors:\n" + r.describeErrors() : null);
        }
        GraphQLRedact.report(rep, s.sensitiveValues);
    }

    /**
     * Masks credential-like variable values in the report's request body and cURL line as soon as the response handler
     * exists, so the error and abort paths (which never reach {@link #check}) keep no secret either.
     */
    public static void maskRequest(TestCase tc, TestCaseReport rep) {
        List<String> secrets = tc.getGraphql().sensitiveValues;
        if (secrets == null || secrets.isEmpty()) return;
        rep.setRequestContent(GraphQLRedact.mask(rep.getRequestContent(), secrets));
        rep.setCurlCmd(GraphQLRedact.mask(rep.getCurlCmd(), secrets));
    }

    static void fail(TestCase tc, TestCaseReport rep, String message, String detail) {
        if (!TestStatus.Failed.status.equals(rep.getStatus())) rep.setFailureReason(FAILURE_REASON);
        rep.setStatus(TestStatus.Failed.status);
        String prev = rep.getError();
        rep.setError(prev == null || prev.trim().isEmpty() ? message : prev + "; " + message);
        if (detail != null) {
            String et = rep.getErrorText();
            rep.setErrorText(et == null || et.trim().isEmpty() ? detail : et + "\n" + detail);
        }
        tc.setFailed(true);
    }
}
