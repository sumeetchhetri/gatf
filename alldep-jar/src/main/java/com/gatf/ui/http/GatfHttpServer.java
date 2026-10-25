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
package com.gatf.ui.http;

/**
 * Δ220: the GATF HTTP server: one listener (HTTP/1.1 and h2c on the same port; HTTP/1.1 and h2 by ALPN when TLS is
 * on), the {@link GatfRoutes} table, WebSocket endpoints and a graceful stop. {@link #create} is the one place that
 * names the server underneath (Jetty 12).
 */
public interface GatfHttpServer {

    static GatfHttpServer create(GatfServerOptions options) {
        return new com.gatf.ui.http.jetty.JettyHttpServer(options);
    }

    /** Plain HTTP (HTTP/1.1 + h2c) on {@code host:port}; port 0 picks a free one ({@link #getPort()} after start). */
    static GatfHttpServer create(String host, int port) {
        return create(GatfServerOptions.of(host, port));
    }

    GatfRoutes routes();

    /** Grizzly's {@code getServerConfiguration().addHttpHandler(handler, path)}. Before or after start. */
    default void addHttpHandler(GatfHttpHandler handler, String path) {
        routes().add(path, handler);
    }

    /** A WebSocket endpoint at exactly {@code path}. Call before {@link #start()}. */
    void addWebSocket(String path, GatfWebSocketHandler handler);

    void start() throws Exception;

    boolean isStarted();

    /** The bound port (the real one when created with port 0); -1 before start. */
    int getPort();

    /** {@code http} or {@code https}. */
    String getScheme();

    /**
     * Stops accepting connections, lets requests in flight finish for up to {@code graceMillis}, then closes
     * everything. Idempotent.
     */
    void shutdown(long graceMillis);

    /** Closes everything now. Idempotent. */
    void shutdownNow();
}
