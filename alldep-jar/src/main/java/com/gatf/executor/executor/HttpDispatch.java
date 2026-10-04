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
package com.gatf.executor.executor;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Δ204: how an API case's request is dispatched. {@link HttpClient#sendAsync} hands every completed response to
 * {@code CompletableFuture}'s default async executor. Where the common pool has fewer than two threads (any host with
 * one or two CPUs: small CI runners and containers), that executor starts a new platform thread per call, so a
 * 5,000-case suite started 5,000 threads. The request now runs as a blocking {@link HttpClient#send} on a virtual
 * thread instead: the returned future is still asynchronous for the callers that fire several requests before waiting
 * (repeat executions, load users), but no platform thread is started per request, and the request's own timeout still
 * applies. {@code -Dgatf.http.dispatch=async} restores the previous {@code sendAsync} path.
 */
public final class HttpDispatch {

    static final String PROP = "gatf.http.dispatch";

    private static final ExecutorService VIRTUAL = Executors.newThreadPerTaskExecutor(Thread.ofVirtual().name("gatf-http-", 0).factory());

    private HttpDispatch() {}

    static final String MAX_TIMEOUT_PROP = "gatf.http.maxTimeoutMs";
    static final long MAX_TIMEOUT_DEFAULT_MS = 600_000L;

    /**
     * Δ204: the request timeout for a call whose configured timeout is {@code configuredMs}. Unset or non-positive
     * used to mean no timeout at all, so a stalled server hung the run forever; it now means the ceiling
     * {@code -Dgatf.http.maxTimeoutMs} (default 10 minutes), which only a hang reaches.
     */
    public static Duration timeout(Integer configuredMs) {
        if (configuredMs != null && configuredMs > 0) return Duration.ofMillis(configuredMs);
        long max = Long.getLong(MAX_TIMEOUT_PROP, MAX_TIMEOUT_DEFAULT_MS);
        return Duration.ofMillis(max > 0 ? max : MAX_TIMEOUT_DEFAULT_MS);
    }

    /** True when {@code -Dgatf.http.dispatch=async} asks for the JDK's {@code sendAsync}. */
    static boolean legacyAsync() {
        return "async".equals(System.getProperty(PROP, "").trim().toLowerCase(Locale.ROOT));
    }

    /**
     * Send {@code request} and complete with its response. A failed send completes exceptionally with a
     * {@link CompletionException} whose cause is the {@link IOException} (or {@link InterruptedException}) the client
     * threw, as {@code sendAsync} does for its dependent stages.
     */
    public static CompletableFuture<HttpResponse<byte[]>> send(HttpClient client, HttpRequest request) {
        if (legacyAsync()) {
            return client.sendAsync(request, BodyHandlers.ofByteArray());
        }
        return CompletableFuture.supplyAsync(() -> {
            try {
                return client.send(request, BodyHandlers.ofByteArray());
            } catch (IOException e) {
                throw new CompletionException(e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new CompletionException(e);
            }
        }, VIRTUAL);
    }
}
