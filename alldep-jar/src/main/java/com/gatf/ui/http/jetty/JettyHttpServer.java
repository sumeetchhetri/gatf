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
package com.gatf.ui.http.jetty;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.Executors;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.eclipse.jetty.alpn.server.ALPNServerConnectionFactory;
import org.eclipse.jetty.http.HttpVersion;
import org.eclipse.jetty.http2.HTTP2Cipher;
import org.eclipse.jetty.http2.server.HTTP2CServerConnectionFactory;
import org.eclipse.jetty.http2.server.HTTP2ServerConnectionFactory;
import org.eclipse.jetty.server.ConnectionFactory;
import org.eclipse.jetty.server.Handler;
import org.eclipse.jetty.server.HttpConfiguration;
import org.eclipse.jetty.server.HttpConnectionFactory;
import org.eclipse.jetty.server.Request;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.server.SecureRequestCustomizer;
import org.eclipse.jetty.server.Server;
import org.eclipse.jetty.server.ServerConnector;
import org.eclipse.jetty.server.SslConnectionFactory;
import org.eclipse.jetty.server.handler.GracefulHandler;
import org.eclipse.jetty.util.Callback;
import org.eclipse.jetty.util.ssl.SslContextFactory;
import org.eclipse.jetty.util.thread.QueuedThreadPool;
import org.eclipse.jetty.websocket.api.Session;
import org.eclipse.jetty.websocket.server.WebSocketUpgradeHandler;

import com.gatf.ui.http.GatfHttpServer;
import com.gatf.ui.http.GatfRoutes;
import com.gatf.ui.http.GatfServerOptions;
import com.gatf.ui.http.GatfWebSocket;
import com.gatf.ui.http.GatfWebSocketHandler;

/**
 * Δ220: the {@link GatfHttpServer} on Jetty 12 (core API, no servlets). One connector: HTTP/1.1 + h2c (upgrade and
 * prior knowledge) for plain HTTP, or HTTP/1.1 + h2 chosen by ALPN over TLS. Handlers run on a bounded platform pool
 * ({@code -Dgatf.ui.virtualThreads=true} runs them on virtual threads instead). The routing is {@link GatfRoutes}; the
 * WebSocket endpoints sit in front of it; a {@link GracefulHandler} lets requests in flight finish on stop.
 */
public final class JettyHttpServer implements GatfHttpServer {

    private static final Logger LOGGER = LogManager.getLogger(JettyHttpServer.class);

    static {
        // Jetty logs through slf4j, which this jar binds to slf4j-simple on stderr: keep its start/stop INFO lines quiet
        if (System.getProperty("org.slf4j.simpleLogger.log.org.eclipse.jetty") == null) {
            System.setProperty("org.slf4j.simpleLogger.log.org.eclipse.jetty", "warn");
        }
    }

    private final GatfServerOptions options;
    private final GatfRoutes routes = new GatfRoutes();
    private final Map<String, GatfWebSocketHandler> sockets = new LinkedHashMap<String, GatfWebSocketHandler>();
    private Server server;
    private ServerConnector connector;

    public JettyHttpServer(GatfServerOptions options) {
        this.options = options;
    }

    @Override
    public GatfRoutes routes() {
        return routes;
    }

    @Override
    public synchronized void addWebSocket(String path, GatfWebSocketHandler handler) {
        if (server != null) throw new IllegalStateException("add WebSocket endpoints before start()");
        sockets.put(GatfRoutes.normalize(path), handler);
    }

    @Override
    public synchronized void start() throws Exception {
        if (server != null) throw new IllegalStateException("already started");
        int max = Math.max(6, Integer.getInteger("gatf.ui.maxThreads", 200));
        QueuedThreadPool pool = new QueuedThreadPool(max, Math.min(8, max));
        pool.setName("gatf-http");
        if (Boolean.getBoolean("gatf.ui.virtualThreads")) pool.setVirtualThreadsExecutor(Executors.newVirtualThreadPerTaskExecutor());
        Server s = new Server(pool);
        s.setStopTimeout(0);

        HttpConfiguration http = new HttpConfiguration();
        http.setSendServerVersion(false);
        http.setSendXPoweredBy(false);
        HttpConnectionFactory h1 = new HttpConnectionFactory(http);
        ConnectionFactory[] factories;
        if (options.tls()) {
            http.addCustomizer(new SecureRequestCustomizer(false));   // SNI host checks off: GATF is reached by IP as often as by name
            SslContextFactory.Server ssl = new SslContextFactory.Server();
            ssl.setKeyStorePath(options.keystorePath);
            char[] pw = options.keystorePassword();
            ssl.setKeyStorePassword(new String(pw));
            java.util.Arrays.fill(pw, '\0');
            ssl.setKeyStoreType(options.keystoreType);
            ssl.setCipherComparator(HTTP2Cipher.COMPARATOR);
            HTTP2ServerConnectionFactory h2 = new HTTP2ServerConnectionFactory(http);
            // ALPN wire names ("http/1.1", not the factory's "HTTP/1.1"), so clients offering http/1.1 only are served
            ALPNServerConnectionFactory alpn = new ALPNServerConnectionFactory("h2", "http/1.1");
            alpn.setDefaultProtocol(h1.getProtocol());
            factories = new ConnectionFactory[] {new SslConnectionFactory(ssl, alpn.getProtocol()), alpn, h2, h1};
        } else {
            factories = new ConnectionFactory[] {h1, new HTTP2CServerConnectionFactory(http)};
        }
        ServerConnector c = new ServerConnector(s, factories);
        c.setHost(options.host);
        c.setPort(options.port);
        c.setReuseAddress(true);
        // fix1: Java's default listen backlog is 50; macOS resets (not drops) connections past it, so a burst of
        // browser or test connections failed there with "Connection reset by peer". The OS caps it (somaxconn).
        c.setAcceptQueueSize(Integer.getInteger("gatf.ui.acceptQueueSize", 1024));
        c.setIdleTimeout(Long.getLong("gatf.ui.idleTimeoutMs", 300_000L));
        s.addConnector(c);

        Handler app = new Dispatcher(routes);
        if (!sockets.isEmpty()) {
            final Map<String, GatfWebSocketHandler> ws = new LinkedHashMap<String, GatfWebSocketHandler>(sockets);
            WebSocketUpgradeHandler wsh = WebSocketUpgradeHandler.from(s, container -> {
                container.setIdleTimeout(java.time.Duration.ofMinutes(30));
                for (Map.Entry<String, GatfWebSocketHandler> e : ws.entrySet()) {
                    final GatfWebSocketHandler h = e.getValue();
                    container.addMapping(e.getKey(), (upgradeRequest, upgradeResponse, callback) -> {
                        if (!h.accept(new JettyRequest(upgradeRequest, ""))) {
                            upgradeResponse.setStatus(403);
                            upgradeResponse.getHeaders().put("Connection", "close");
                            callback.succeeded();
                            return null;
                        }
                        return new Endpoint(h);
                    });
                }
            });
            wsh.setHandler(app);
            app = wsh;
        }
        s.setHandler(new GracefulHandler(app));
        server = s;
        connector = c;
        try {
            s.start();
        } catch (Exception e) {
            try {
                s.stop();
            } catch (Exception ignore) {
                // nothing more to release
            }
            server = null;
            connector = null;
            throw e;
        }
    }

    @Override
    public synchronized boolean isStarted() {
        return server != null && server.isStarted();
    }

    @Override
    public synchronized int getPort() {
        return connector == null ? -1 : connector.getLocalPort();
    }

    @Override
    public String getScheme() {
        return options.tls() ? "https" : "http";
    }

    @Override
    public void shutdown(long graceMillis) {
        Server s;
        synchronized (this) {
            s = server;
        }
        if (s == null || s.isStopped()) return;
        s.setStopTimeout(Math.max(0L, graceMillis));
        try {
            s.stop();
        } catch (Exception e) {
            LOGGER.warn("server stop: {}", e.toString());
        }
    }

    @Override
    public void shutdownNow() {
        shutdown(0L);
    }

    /** The most of an unread request body read and dropped at the end of a response (keeps the reply readable). */
    static final long DRAIN_MAX = Long.getLong("gatf.ui.drainMaxBytes", 16L * 1024 * 1024);

    /** Routes each request to its {@link GatfRoutes} handler and runs it behind the seam. */
    static final class Dispatcher extends Handler.Abstract {
        private final GatfRoutes routes;

        Dispatcher(GatfRoutes routes) {
            super(InvocationType.BLOCKING);
            this.routes = routes;
        }

        @Override
        public boolean handle(Request request, Response response, Callback callback) {
            // Δ217 follow-up: an Upgrade this server did not perform (h2c is done before this point; anything else, or an
            // h2c request with a body) is answered normally and the connection is closed after it, on every route
            if (request.getHeaders().get("Upgrade") != null && request.getConnectionMetaData().getHttpVersion() != HttpVersion.HTTP_2) {
                response.getHeaders().put("Connection", "close");
            }
            String path = request.getHttpURI().getDecodedPath();
            GatfRoutes.Match m = routes.match(path);
            if (m == null) {
                writeError(response, callback, 404);
                return true;
            }
            final JettyRequest req = new JettyRequest(request, m.contextPath);
            JettyResponse res = new JettyResponse(response, callback, done -> req.drainThen(DRAIN_MAX, done));
            try {
                m.handler.service(req, res);
            } catch (Throwable t) {
                LOGGER.warn("{} {} failed: {}", request.getMethod(), request.getHttpURI().getPath(), t.toString(), t);
                if (res.resetForError()) {
                    res.setStatus(500);
                    res.setContentType(com.gatf.ui.http.ErrorPage.CONTENT_TYPE);
                    try {
                        res.getOutputStream().write(com.gatf.ui.http.ErrorPage.html(500));
                    } catch (IOException e) {
                        res.complete(e);
                        return true;
                    }
                } else {
                    res.complete(t);
                    return true;
                }
            }
            if (!res.isSuspended()) res.complete(null);
            return true;
        }
    }

    /** One WebSocket connection behind the seam. */
    /** Public: Jetty binds the listener methods through method handles. */
    public static final class Endpoint implements Session.Listener.AutoDemanding, GatfWebSocket {
        private final GatfWebSocketHandler handler;
        private volatile Session session;
        private volatile boolean closed;

        Endpoint(GatfWebSocketHandler handler) {
            this.handler = handler;
        }

        @Override
        public void onWebSocketOpen(Session s) {
            session = s;
            handler.onOpen(this);
        }

        @Override
        public void onWebSocketText(String message) {
            handler.onMessage(this, message);
        }

        @Override
        public void onWebSocketClose(int statusCode, String reason) {
            closed = true;
            handler.onClose(this);
        }

        @Override
        public void onWebSocketError(Throwable cause) {
            closed = true;   // the close callback follows
        }

        @Override
        public boolean isConnected() {
            Session s = session;
            return !closed && s != null && s.isOpen();
        }

        @Override
        public void send(String text) throws IOException {
            Session s = session;
            if (closed || s == null || !s.isOpen()) throw new IOException("WebSocket closed");
            org.eclipse.jetty.websocket.api.Callback.Completable cb = new org.eclipse.jetty.websocket.api.Callback.Completable();
            s.sendText(text, cb);
            try {
                cb.get(30, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            } catch (Exception e) {
                throw new IOException(e.getMessage(), e);
            }
        }

        @Override
        public void close() {
            Session s = session;
            if (s != null) s.close();
        }
    }

    static void writeError(Response response, Callback callback, int status) {
        byte[] b = com.gatf.ui.http.ErrorPage.html(status);
        response.setStatus(status);
        response.getHeaders().put("Content-Type", com.gatf.ui.http.ErrorPage.CONTENT_TYPE);
        response.getHeaders().put("Content-Length", Integer.toString(b.length));
        response.write(true, ByteBuffer.wrap(b), callback);
    }
}
