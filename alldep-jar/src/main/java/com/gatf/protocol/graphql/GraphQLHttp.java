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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;

/**
 * Δ164: the GraphQL send path, used by API cases and the seleasy {@code graphql} step. It wraps one ordinary
 * {@code sendAsync} with the two GraphQL extras: the opt-in schema check (introspection, cached per run) before the
 * request, and the Apollo persisted-query retry ({@code PersistedQueryNotFound} → resend once with the query) after it.
 * The request's own headers (auth included) are reused for both; nothing is logged.
 */
public final class GraphQLHttp {

    private GraphQLHttp() {
    }

    /**
     * @param request the request as built by the caller, whose body is {@code spec}'s first body
     * @param runKey  identifies the run for the schema cache (the executor's context object)
     */
    public static CompletableFuture<HttpResponse<byte[]>> sendAsync(HttpClient client, HttpRequest request, GraphQLSpec spec, Object runKey) {
        if (spec.isSchemaCheck()) {
            spec.schemaFindings = schemaFindings(client, request, spec, runKey);
        }
        CompletableFuture<HttpResponse<byte[]>> f = client.sendAsync(request, BodyHandlers.ofByteArray());
        if (!spec.isPersisted() || spec.fullBody == null) return f;
        return f.thenCompose(resp -> {
            GraphQLResponse r = GraphQLResponse.parse(bodyText(resp));
            if (!r.persistedQueryNotFound()) return CompletableFuture.completedFuture(resp);
            spec.retried = true;
            HttpRequest again = HttpRequest.newBuilder(request, (n, v) -> true)
                    .POST(BodyPublishers.ofString(spec.fullBody, StandardCharsets.UTF_8)).build();
            return client.sendAsync(again, BodyHandlers.ofByteArray());
        });
    }

    static List<String> schemaFindings(HttpClient client, HttpRequest request, GraphQLSpec spec, Object runKey) {
        List<String> out = new ArrayList<String>();
        if (spec.getQuery() == null || spec.getQuery().trim().isEmpty()) {
            out.add("schemaCheck: needs the query text (only a persistedQueryHash is set)");
            return out;
        }
        GraphQLQueryShape.Operation op;
        try {
            op = GraphQLQueryShape.parse(spec.getQuery(), spec.getOperationName());
        } catch (IllegalArgumentException e) {
            out.add("schemaCheck: the query does not parse: " + e.getMessage());
            return out;
        }
        URI u = request.uri();
        String key = u.getScheme() + "://" + u.getRawAuthority() + (u.getRawPath() == null ? "" : u.getRawPath());
        GraphQLSchema.Roots roots = GraphQLSchema.roots(runKey, key, () -> {
            HttpRequest ir = HttpRequest.newBuilder(request, (n, v) -> true)
                    .POST(BodyPublishers.ofString(GraphQLSchema.introspectionBody(), StandardCharsets.UTF_8)).build();
            try {
                return bodyText(client.send(ir, BodyHandlers.ofByteArray()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted");
            } catch (IOException e) {
                throw new IllegalStateException(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + e.getMessage()));
            }
        });
        out.addAll(GraphQLSchema.check(op, roots));
        return out;
    }

    /** The response body as text, gunzipped when the server compressed it. */
    public static String bodyText(HttpResponse<byte[]> resp) {
        byte[] b = resp.body();
        if (b == null) return "";
        String enc = resp.headers().firstValue("Content-Encoding").orElse("").toLowerCase(Locale.ROOT);
        if (enc.contains("gzip")) {
            try (InputStream in = new GZIPInputStream(new ByteArrayInputStream(b))) {
                b = in.readAllBytes();
            } catch (IOException e) {
                // not really gzip: read as is
            }
        } else if (enc.contains("deflate")) {
            try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(b))) {
                b = in.readAllBytes();
            } catch (IOException e) {
                try (InputStream in = new InflaterInputStream(new ByteArrayInputStream(b), new Inflater(true))) {   // raw deflate
                    b = in.readAllBytes();
                } catch (IOException e2) {
                    // not really deflate: read as is
                }
            }
        }
        return new String(b, StandardCharsets.UTF_8);
    }
}
