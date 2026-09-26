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

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;

/** Δ170: posts one push body; returns the HTTP status. Tests swap in a fake; production uses {@link #JDK}. */
@FunctionalInterface
public interface MetricsTransport {

    int post(URI url, Map<String, String> headers, byte[] body, int timeoutMs) throws Exception;

    /** The JDK HttpClient (no new dependency). One client per process; redirects are not followed; each push, body included, is bounded by {@code timeoutMs}. */
    MetricsTransport JDK = new MetricsTransport() {
        private volatile HttpClient client;

        private HttpClient client(int timeoutMs) {
            HttpClient c = client;
            if (c == null) {
                synchronized (this) {
                    if (client == null) {
                        client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(Math.max(250, timeoutMs)))
                                .followRedirects(HttpClient.Redirect.NEVER).build();
                    }
                    c = client;
                }
            }
            return c;
        }

        public int post(URI url, Map<String, String> headers, byte[] body, int timeoutMs) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(url).timeout(Duration.ofMillis(Math.max(250, timeoutMs)))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(body));
            for (Map.Entry<String, String> h : headers.entrySet()) b.header(h.getKey(), h.getValue());
            // the request timeout covers only the response headers: bound the whole exchange (a receiver that stalls in
            // the body must not hang the worker), and cancel it when the bound is hit
            java.util.concurrent.CompletableFuture<HttpResponse<Void>> f = client(timeoutMs).sendAsync(b.build(),
                    HttpResponse.BodyHandlers.discarding());
            try {
                return f.get(Math.max(250, timeoutMs), java.util.concurrent.TimeUnit.MILLISECONDS).statusCode();
            } catch (java.util.concurrent.TimeoutException e) {
                f.cancel(true);
                throw new java.net.http.HttpTimeoutException("no complete response within " + Math.max(250, timeoutMs) + " ms");
            } catch (java.util.concurrent.ExecutionException e) {
                f.cancel(true);
                throw e.getCause() instanceof Exception ? (Exception) e.getCause() : e;
            } catch (InterruptedException e) {
                f.cancel(true);
                throw e;
            }
        }
    };
}
