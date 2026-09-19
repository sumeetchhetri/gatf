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

import java.io.File;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.UnaryOperator;

/**
 * Δ164: runtime of the seleasy {@code graphql} step (see {@code GraphQLCommand}). The generated script calls
 * {@link #run} with its own {@code evaluate} as the templater: it is applied to the URL, header values, each
 * variable value and the {@code data}/{@code errors-contain} expectations, never to the query. A failed check throws,
 * which fails the step; on success the response's {@code data} is returned as maps and lists.
 */
public final class GraphQLStep {

    public static final int EXPECT_ERRORS = 1;
    public static final int PERSISTED = 2;
    public static final int SCHEMA_CHECK = 4;

    /** Default request timeout when the run sets none. */
    static final long DEFAULT_TIMEOUT_MS = 60000;

    private GraphQLStep() {
    }

    /**
     * @param context  the run's AcceptanceTestContext (resolves {@code @file} queries and the timeout), or null
     * @param queryB64 the query, Base64 (UTF-8), so no character is altered on its way through generated Java;
     *                 {@code @path} (also Base64) reads it from a file
     * @param varsB64  the variables JSON, Base64, or empty
     */
    public static Object run(Object context, UnaryOperator<String> eval, String url, String queryB64, String varsB64, String op,
            String[] headers, String[] dataNodes, String[] errorsContain, String hash, int flags) throws Exception {
        return run(context, com.gatf.executor.executor.TestCaseExecutorUtil.getClient(), eval, url, queryB64, varsB64, op, headers,
                dataNodes, errorsContain, hash, flags);
    }

    static Object run(Object context, HttpClient client, UnaryOperator<String> eval, String url, String queryB64, String varsB64,
            String op, String[] headers, String[] dataNodes, String[] errorsContain, String hash, int flags) throws Exception {
        UnaryOperator<String> t = eval == null ? UnaryOperator.identity() : eval;
        GraphQLSpec spec = new GraphQLSpec();
        String query = b64(queryB64);
        if (query.startsWith("@")) query = readQueryFile(context, query.substring(1).trim());
        spec.setQuery(query);
        spec.setVariables(varsB64 == null || varsB64.isEmpty() ? null : b64(varsB64));
        spec.setOperationName(op == null || op.isEmpty() ? null : op);
        spec.setPersistedQueryHash(hash == null || hash.isEmpty() ? null : hash);
        spec.setPersisted((flags & PERSISTED) != 0 ? Boolean.TRUE : null);
        spec.setExpectErrors((flags & EXPECT_ERRORS) != 0 ? Boolean.TRUE : null);
        spec.setSchemaCheck((flags & SCHEMA_CHECK) != 0 ? Boolean.TRUE : null);
        if (errorsContain != null && errorsContain.length > 0) {
            List<String> l = new ArrayList<String>();
            for (String e : errorsContain) l.add(t.apply(e));
            spec.setErrorsContain(l);
        }
        List<String> data = new ArrayList<String>();
        if (dataNodes != null) for (String d : dataNodes) data.add(t.apply(d));

        GraphQLBody.Bodies bodies = GraphQLBody.build(spec, t);
        spec.firstBody = bodies.first;
        spec.fullBody = bodies.full;
        List<String> secrets = GraphQLVariables.sensitiveValues(bodies.variables);

        String target = t.apply(url).trim();
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(target)).POST(BodyPublishers.ofString(bodies.first, StandardCharsets.UTF_8));
        boolean ct = false, accept = false;
        if (headers != null) {
            for (String h : headers) {
                int i = h.indexOf(':');
                if (i <= 0) throw new IllegalArgumentException("graphql: header must be 'Name: value'");
                String name = h.substring(0, i).trim();
                String value = t.apply(h.substring(i + 1).trim());
                ct |= name.equalsIgnoreCase("Content-Type");
                accept |= name.equalsIgnoreCase("Accept");
                b.header(name, value);
                if (value.length() >= 4 && sensitiveHeader(name)) secrets.add(value);
            }
        }
        if (!ct) b.header("Content-Type", "application/json");
        if (!accept) b.header("Accept", "application/json");
        long timeout = timeoutMs(context);
        b.timeout(Duration.ofMillis(timeout));

        HttpResponse<byte[]> resp;
        try {
            resp = GraphQLHttp.sendAsync(client, b.build(), spec, context).get(timeout * 2 + 1000, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            throw new RuntimeException("graphql " + safeUrl(target) + ": " + c.getClass().getSimpleName() + (c.getMessage() == null ? "" : " " + c.getMessage()));
        } catch (TimeoutException e) {
            throw new RuntimeException("graphql " + safeUrl(target) + ": no response within " + timeout + "ms");
        }
        String body = GraphQLHttp.bodyText(resp);
        GraphQLResponse r = GraphQLResponse.parse(body);
        List<String> failures = new ArrayList<String>();
        if (spec.schemaFindings != null) failures.addAll(spec.schemaFindings);
        if (r.invalid != null && (resp.statusCode() < 200 || resp.statusCode() > 299)) {
            failures.add("HTTP " + resp.statusCode() + " (" + r.invalid + ")");
        } else {
            failures.addAll(GraphQLAssertions.check(r, spec.isExpectErrors(), spec.getErrorsContain(), data));
        }
        if (!failures.isEmpty()) {
            throw new RuntimeException(GraphQLRedact.mask("graphql " + safeUrl(target) + " (HTTP " + resp.statusCode() + "): " + String.join("; ", failures), secrets));
        }
        return r.data == null ? null : GraphQLVariables.OM.convertValue(r.data, Object.class);
    }

    static String b64(String s) {
        return s == null || s.isEmpty() ? "" : new String(Base64.getDecoder().decode(s), StandardCharsets.UTF_8);
    }

    private static String readQueryFile(Object context, String path) throws Exception {
        File f = null;
        if (context instanceof com.gatf.executor.core.AcceptanceTestContext) {
            f = ((com.gatf.executor.core.AcceptanceTestContext) context).getResourceFile(path);
        }
        if (f == null || !f.isFile()) f = new File(path);
        if (!f.isFile()) throw new IllegalArgumentException("graphql: query file not found: " + path);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static long timeoutMs(Object context) {
        if (context instanceof com.gatf.executor.core.AcceptanceTestContext) {
            com.gatf.executor.core.AcceptanceTestContext c = (com.gatf.executor.core.AcceptanceTestContext) context;
            Integer t = c.getGatfExecutorConfig() == null ? null : c.getGatfExecutorConfig().getHttpRequestTimeout();
            if (t != null && t > 0) return t;
        }
        return DEFAULT_TIMEOUT_MS;
    }

    private static final List<String> SENSITIVE_HEADERS = Arrays.asList("authorization", "proxy-authorization", "cookie", "x-api-key", "api-key", "apikey", "x-auth-token");

    static boolean sensitiveHeader(String name) {
        String n = name.toLowerCase(java.util.Locale.ROOT);
        return SENSITIVE_HEADERS.contains(n) || n.contains("token") || n.contains("secret");
    }

    /** The URL without its query string and user info (may carry keys). */
    static String safeUrl(String u) {
        try {
            URI x = URI.create(u);
            return x.getScheme() + "://" + x.getHost() + (x.getPort() > 0 ? ":" + x.getPort() : "") + (x.getRawPath() == null ? "" : x.getRawPath());
        } catch (Exception e) {
            return "(url)";
        }
    }
}
