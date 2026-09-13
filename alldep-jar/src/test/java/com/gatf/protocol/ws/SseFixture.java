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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;

import com.sun.net.httpserver.HttpServer;

/**
 * Δ166 test fixture: an in-process SSE server on {@code com.sun.net.httpserver}.
 * <ul>
 * <li>{@code /events}: a comment, {@code status: ready}, a two-line {@code price} JSON, a default-type
 * {@code message}, then keep-alive comments until the client goes ({@code ?end=1} ends the stream instead);</li>
 * <li>{@code /plain}: HTTP 200 text/plain (not an event stream);</li>
 * <li>{@code /whoami}: one event with the request's Authorization header.</li>
 * </ul>
 */
final class SseFixture implements AutoCloseable {

    private final HttpServer server;
    final AtomicInteger finished = new AtomicInteger();

    SseFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setExecutor(java.util.concurrent.Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r, "sse-fixture");
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/events", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/event-stream; charset=utf-8");
            ex.sendResponseHeaders(200, 0);
            boolean end = String.valueOf(ex.getRequestURI().getQuery()).contains("end=1");
            try (OutputStream o = ex.getResponseBody()) {
                w(o, ": welcome\n\n");
                w(o, "event: status\ndata: ready\n\n");
                w(o, "event: price\r\ndata: {\"symbol\":\"ACME\",\r\ndata: \"price\":12.5}\r\nid: 7\r\n\r\n");
                w(o, "data: plain message\n\n");
                if (!end) {
                    for (int i = 0; i < 300; i++) {   // ~30 s at most
                        Thread.sleep(100);
                        w(o, ": keep-alive\n\n");
                    }
                }
            } catch (IOException | InterruptedException e) {
                // client went away
            } finally {
                finished.incrementAndGet();
            }
        });
        server.createContext("/plain", ex -> {
            byte[] b = "not an event stream".getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "text/plain");
            ex.sendResponseHeaders(200, b.length);
            try (OutputStream o = ex.getResponseBody()) {
                o.write(b);
            }
        });
        server.createContext("/enc", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream o = ex.getResponseBody()) {
                w(o, "data: accept-encoding=" + ex.getRequestHeaders().getFirst("Accept-Encoding") + "\n\n");
            }
        });
        server.createContext("/whoami", ex -> {
            ex.getResponseHeaders().add("Content-Type", "text/event-stream");
            ex.sendResponseHeaders(200, 0);
            try (OutputStream o = ex.getResponseBody()) {
                w(o, "event: who\ndata: {\"authorization\":\"" + ex.getRequestHeaders().getFirst("Authorization") + "\"}\n\n");
            }
        });
        server.start();
    }

    String url(String path) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + path;
    }

    private static void w(OutputStream o, String s) throws IOException {
        o.write(s.getBytes(StandardCharsets.UTF_8));
        o.flush();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
