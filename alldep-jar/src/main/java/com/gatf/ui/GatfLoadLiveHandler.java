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
package com.gatf.ui;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import java.util.function.Predicate;

import org.glassfish.grizzly.http.Method;
import org.glassfish.grizzly.http.server.HttpHandler;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.grizzly.http.server.Response;
import org.glassfish.grizzly.http.util.HttpStatus;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.perf.live.LiveLoadFrames;
import com.gatf.executor.perf.live.LiveLoadHub;
import com.gatf.secret.Redactor;

/**
 * Δ195: the live load view's feed, from the Δ170 metric stream ({@link LiveLoadHub}); login-protected like every
 * console route, and behind the Δ188 Host/Origin rules ({@code UiGuard.guardAll}).
 * <pre>
 *   GET /loadlive                     Server-Sent Events: "hello" ({thresholds, error?, seq}), then one frame per
 *                                     snapshot (id = seq, so an EventSource reconnect resumes with Last-Event-ID),
 *                                     ": ping" comments while idle. The response is suspended: open streams hold
 *                                     no Grizzly worker thread; one pusher thread per handler writes them all.
 *   GET /loadlive/snapshot?after=N    JSON {thresholds, error?, seq, frames}: the frames newer than N (polling fallback)
 * </pre>
 * Thresholds are the {@code slo.thresholds} of the selected config ({@code ?config=}, as the other routes), read
 * without saving the config back. Every JSON body passes the secret redactor.
 */
public class GatfLoadLiveHandler extends HttpHandler {

    /** Streams served at once (suspended responses; they hold no worker thread). */
    static final int MAX_STREAMS = 16;
    /** A stream ends after this long; the EventSource reconnects and resumes where it was. */
    static final long MAX_STREAM_MS = 30L * 60 * 1000;
    static final AtomicInteger STREAMS = new AtomicInteger();
    private static final ObjectMapper OM = new ObjectMapper();

    private final Predicate<Request> auth;
    private final Function<Request, String> sloSpec;
    private final LiveLoadHub hub;
    private final long pingMs;

    public GatfLoadLiveHandler(final GatfConfigToolMojoInt mojo) {
        this(mojo::isAuthenticated, r -> {
            try {
                return sloThresholds(mojo, r.getParameter("config"));
            } catch (Exception e) {
                throw new IllegalStateException(e.getMessage(), e);
            }
        }, LiveLoadHub.shared(), 15000L);
    }

    GatfLoadLiveHandler(Predicate<Request> auth, Function<Request, String> sloSpec, LiveLoadHub hub, long pingMs) {
        this.auth = auth;
        this.sloSpec = sloSpec;
        this.hub = hub;
        this.pingMs = Math.max(10L, pingMs);
    }

    @Override
    public void service(Request request, Response response) throws Exception {
        if (!auth.test(request)) {
            response.setStatus(401);
            return;
        }
        response.setHeader("Cache-Control", "no-cache, no-store");
        String sub = resource(request.getRequestURI());
        if (!Method.GET.equals(request.getMethod())) {
            writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("only GET is supported here"));
            return;
        }
        if (sub.isEmpty()) {
            stream(request, response);
        } else if (sub.equals("snapshot")) {
            long after = after(request.getParameter("after"), -1L);
            Map<String, Object> out = hello(request);
            out.put("frames", hub.since(after < 0 ? hub.lastSeq() : after));
            writeJson(response, HttpStatus.OK_200, out);
        } else {
            writeJson(response, HttpStatus.NOT_FOUND_404, err("unknown resource"));
        }
    }

    private void stream(Request request, Response response) throws Exception {
        if (STREAMS.incrementAndGet() > MAX_STREAMS) {
            STREAMS.decrementAndGet();
            writeJson(response, HttpStatus.SERVICE_UNAVAILABLE_503, err("too many live views are open"));
            return;
        }
        LiveLoadHub.Client client = hub.attach();
        boolean handedOver = false;
        try {
            Map<String, Object> hello = hello(request);
            String resume = request.getHeader("Last-Event-ID");
            long after = after(resume != null ? resume : request.getParameter("after"), -1L);
            response.setContentType("text/event-stream; charset=utf-8");
            response.setStatus(HttpStatus.OK_200);
            // suspended: the worker thread goes back to the pool; the pusher thread writes from now on
            response.suspend();
            Stream st = new Stream(response, response.getWriter(), client, System.currentTimeMillis() + MAX_STREAM_MS);
            handedOver = true;   // from here finish(st) owns the clean-up
            if (open(st, hub, hello, after)) add(st);
            else finish(st);
        } finally {
            if (!handedOver) {
                client.close();
                STREAMS.decrementAndGet();
                if (response.isSuspended()) response.resume();
            }
        }
    }

    /** One open SSE response. */
    static final class Stream {
        final Response response;
        final Writer w;
        final LiveLoadHub.Client client;
        final long end;
        long last, lastWrite;
        private final java.util.concurrent.atomic.AtomicBoolean done = new java.util.concurrent.atomic.AtomicBoolean();

        Stream(Response response, Writer w, LiveLoadHub.Client client, long end) {
            this.response = response;
            this.w = w;
            this.client = client;
            this.end = end;
        }
    }

    private final java.util.concurrent.CopyOnWriteArrayList<Stream> streams = new java.util.concurrent.CopyOnWriteArrayList<Stream>();
    private Thread pusher;

    private synchronized void add(Stream st) {
        streams.add(st);
        if (pusher == null || !pusher.isAlive()) {
            pusher = new Thread(this::pushLoop, "gatf-loadlive-push");
            pusher.setDaemon(true);
            pusher.start();
        }
        notifyAll();
    }

    /** The one thread that writes to every open stream: new frames as they come, a ping while idle. */
    private void pushLoop() {
        try {
            while (true) {
                synchronized (this) {
                    while (streams.isEmpty()) wait();
                }
                long min = Long.MAX_VALUE;
                for (Stream st : streams) min = Math.min(min, st.last);
                hub.await(min, pingMs);
                long now = System.currentTimeMillis();
                for (Stream st : streams) {
                    if (!step(st, hub, now, pingMs)) finish(st);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Throwable t) {
            for (Stream st : streams) finish(st);   // never leave a client hanging on a dead pusher
            synchronized (this) {
                pusher = null;
            }
        }
    }

    /** Ends {@code st} once: detaches it from the hub and completes the suspended response. */
    void finish(Stream st) {
        if (!st.done.compareAndSet(false, true)) return;
        streams.remove(st);
        st.client.close();
        STREAMS.decrementAndGet();
        try {
            if (st.response.isSuspended()) st.response.resume();
        } catch (Throwable t) {
            // the connection is gone already
        }
    }

    /**
     * Writes {@code retry} + the hello event, then the frames after {@code after} (none before now when
     * {@code after < 0}; a stale id, e.g. from before a server restart, starts fresh and the hello's {@code seq}
     * tells the client so). False when the client is gone.
     */
    static boolean open(Stream st, LiveLoadHub hub, Map<String, Object> hello, long after) {
        st.last = after < 0 || after > hub.lastSeq() ? hub.lastSeq() : after;
        try {
            hello.put("seq", st.last);
            st.w.write("retry: 3000\n\nevent: hello\ndata: " + json(hello) + "\n\n");
            st.w.flush();
            st.lastWrite = System.currentTimeMillis();
            return step(st, hub, st.lastWrite, Long.MAX_VALUE);
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    /**
     * One write to {@code st}: the frames newer than its last id, else a ping comment once {@code pingMs} passed
     * without a write. False when the client is gone or the stream reached its end of life.
     */
    static boolean step(Stream st, LiveLoadHub hub, long now, long pingMs) {
        try {
            List<Map<String, Object>> fs = hub.since(st.last);
            if (!fs.isEmpty()) {
                StringBuilder b = new StringBuilder();
                for (Map<String, Object> f : fs) {
                    st.last = (Long) f.get("seq");
                    b.append("id: ").append(st.last).append("\ndata: ").append(json(f)).append("\n\n");
                }
                st.w.write(b.toString());
                st.w.flush();
                st.lastWrite = now;
            } else if (now - st.lastWrite >= pingMs) {
                st.w.write(": ping\n\n");
                st.w.flush();
                st.lastWrite = now;
            }
            return now < st.end;
        } catch (IOException | RuntimeException e) {
            return false;
        }
    }

    private Map<String, Object> hello(Request request) {
        Map<String, Object> out;
        try {
            out = LiveLoadFrames.thresholds(sloSpec.apply(request));
        } catch (Exception e) {
            out = LiveLoadFrames.thresholds(null);
            out.put("error", Redactor.mask("cannot read the config: " + e.getMessage()));
        }
        out.put("seq", hub.lastSeq());
        return out;
    }

    /**
     * The {@code slo.thresholds} of the config the console selected ({@code configName}, guarded like every route),
     * else {@code gatf-config.json}, else {@code gatf-config.xml}. Read only: unlike the editing routes, nothing is
     * written back.
     */
    static String sloThresholds(GatfConfigToolMojoInt mojo, String configName) throws Exception {
        File f = GatfConfigToolUtil.selectedExecutorConfigFile(mojo, configName);
        if (f == null) {
            f = new File(mojo.getRootDir(), "gatf-config.json");
            if (!f.exists()) f = new File(mojo.getRootDir(), "gatf-config.xml");
        }
        if (!f.isFile()) return null;
        com.gatf.executor.core.GatfExecutorConfig cfg;
        synchronized (mojo) {
            try (InputStream in = new FileInputStream(f)) {
                cfg = com.gatf.executor.core.GatfTestCaseExecutorUtil.getConfig(in, f.getName().toLowerCase().endsWith(".xml"));
            }
        }
        return cfg == null || cfg.getSlo() == null ? null : cfg.getSlo().getThresholds();
    }

    static long after(String v, long dflt) {
        if (v == null || v.trim().isEmpty()) return dflt;
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException e) {
            return dflt;
        }
    }

    static String resource(String uri) {
        String s = uri != null && uri.startsWith("/loadlive") ? uri.substring("/loadlive".length()) : (uri == null ? "" : uri);
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static Map<String, Object> err(String m) {
        Map<String, Object> e = new LinkedHashMap<String, Object>();
        e.put("error", m);
        return e;
    }

    static String json(Object o) throws IOException {
        return Redactor.maskJson(OM.writeValueAsString(o));
    }

    static void writeJson(Response response, HttpStatus status, Object o) throws IOException {
        byte[] b = json(o).getBytes(StandardCharsets.UTF_8);
        response.setStatus(status);
        response.setContentType("application/json; charset=utf-8");
        response.setContentLength(b.length);
        response.getOutputStream().write(b);
    }
}
