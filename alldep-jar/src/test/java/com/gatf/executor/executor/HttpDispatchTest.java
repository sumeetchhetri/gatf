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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

/** Δ204: {@link HttpDispatch}, the API case's request dispatch and the hang ceiling on request timeouts. */
class HttpDispatchTest {

    static HttpServer svc;
    static String base;
    static final HttpClient CLIENT = HttpClient.newHttpClient();

    @BeforeAll
    static void start() throws IOException {
        System.setProperty("sun.net.httpserver.nodelay", "true");
        svc = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 64);
        svc.createContext("/ok", ex -> {
            ex.getRequestBody().readAllBytes();
            byte[] b = "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, b.length);
            ex.getResponseBody().write(b);
            ex.close();
        });
        svc.createContext("/slow", ex -> {
            try {
                Thread.sleep(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            ex.sendResponseHeaders(204, -1);
            ex.close();
        });
        svc.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "dispatch-test-svc");
            t.setDaemon(true);
            return t;
        }));
        svc.start();
        base = "http://127.0.0.1:" + svc.getAddress().getPort();
    }

    @AfterAll
    static void stop() {
        if (svc != null) svc.stop(0);
    }

    @AfterEach
    void clearProps() {
        System.clearProperty(HttpDispatch.PROP);
        System.clearProperty(HttpDispatch.MAX_TIMEOUT_PROP);
    }

    static HttpRequest get(String path) {
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10)).build();
    }

    @Test
    void completesWithTheResponse() throws Exception {
        HttpResponse<byte[]> r = HttpDispatch.send(CLIENT, get("/ok")).get(10, TimeUnit.SECONDS);
        assertEquals(200, r.statusCode());
        assertEquals("{\"ok\":true}", new String(r.body(), StandardCharsets.UTF_8));
    }

    @Test
    void manyRequestsStartNoPlatformThreadEach() throws Exception {
        for (int i = 0; i < 20; i++) HttpDispatch.send(CLIENT, get("/ok")).get(10, TimeUnit.SECONDS);   // warm the client
        long before = ManagementFactory.getThreadMXBean().getTotalStartedThreadCount();   // platform threads only
        for (int i = 0; i < 300; i++) {
            HttpDispatch.send(CLIENT, get("/ok")).whenComplete((r, e) -> { }).get(10, TimeUnit.SECONDS);
        }
        long started = ManagementFactory.getThreadMXBean().getTotalStartedThreadCount() - before;
        assertTrue(started < 30, "platform threads started for 300 requests: " + started);
    }

    @Test
    void concurrentCallersStayConcurrent() throws Exception {
        long t = System.nanoTime();
        List<CompletableFuture<HttpResponse<byte[]>>> fs = new ArrayList<>();
        for (int i = 0; i < 4; i++) fs.add(HttpDispatch.send(CLIENT, get("/slow")));   // fired before any is awaited
        for (CompletableFuture<HttpResponse<byte[]>> f : fs) assertEquals(204, f.get(20, TimeUnit.SECONDS).statusCode());
        long ms = (System.nanoTime() - t) / 1_000_000;
        assertTrue(ms < 9000, "four 3 s requests took " + ms + " ms: they ran one after another");
    }

    @Test
    void aRefusedConnectionFailsWithTheIoException() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        HttpRequest r = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/")).timeout(Duration.ofSeconds(5)).build();
        CompletableFuture<HttpResponse<byte[]>> f = HttpDispatch.send(CLIENT, r);
        CompletableFuture<Throwable> seen = new CompletableFuture<>();
        f.whenComplete((resp, err) -> seen.complete(err));
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertInstanceOf(IOException.class, e.getCause());
        // what TestCaseResponseHandler.handle receives: a CompletionException it unwraps to the IOException
        Throwable err = seen.get(10, TimeUnit.SECONDS);   // waits for the callback itself, not just the future
        assertInstanceOf(CompletionException.class, err);
        assertInstanceOf(IOException.class, err.getCause());
    }

    @Test
    void theRequestTimeoutStillApplies() {
        HttpRequest r = HttpRequest.newBuilder(URI.create(base + "/slow")).timeout(Duration.ofMillis(300)).build();
        long t = System.nanoTime();
        ExecutionException e = assertThrows(ExecutionException.class, () -> HttpDispatch.send(CLIENT, r).get(10, TimeUnit.SECONDS));
        assertInstanceOf(HttpTimeoutException.class, e.getCause());
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2500, "the 300 ms timeout did not cut the 3 s call short");
    }

    @Test
    void legacyAsyncPropertyUsesSendAsync() throws Exception {
        System.setProperty(HttpDispatch.PROP, " ASYNC ");
        assertTrue(HttpDispatch.legacyAsync());
        assertEquals(200, HttpDispatch.send(CLIENT, get("/ok")).get(10, TimeUnit.SECONDS).statusCode());
        System.setProperty(HttpDispatch.PROP, "virtual");
        assertTrue(!HttpDispatch.legacyAsync());
    }

    @Test
    void timeoutUsesTheConfiguredValueElseTheCeiling() {
        assertEquals(Duration.ofMillis(1500), HttpDispatch.timeout(1500));
        assertEquals(Duration.ofMillis(HttpDispatch.MAX_TIMEOUT_DEFAULT_MS), HttpDispatch.timeout(null));
        assertEquals(Duration.ofMillis(HttpDispatch.MAX_TIMEOUT_DEFAULT_MS), HttpDispatch.timeout(0));
        assertEquals(Duration.ofMillis(HttpDispatch.MAX_TIMEOUT_DEFAULT_MS), HttpDispatch.timeout(-5));
        System.setProperty(HttpDispatch.MAX_TIMEOUT_PROP, "2000");
        assertEquals(Duration.ofMillis(2000), HttpDispatch.timeout(null));
        assertEquals(Duration.ofMillis(1500), HttpDispatch.timeout(1500));
        System.setProperty(HttpDispatch.MAX_TIMEOUT_PROP, "0");   // nonsense: the default stands
        assertEquals(Duration.ofMillis(HttpDispatch.MAX_TIMEOUT_DEFAULT_MS), HttpDispatch.timeout(null));
    }
}
