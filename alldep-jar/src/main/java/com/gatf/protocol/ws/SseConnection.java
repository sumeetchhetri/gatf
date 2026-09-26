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
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Δ166: a server-sent events subscription over plain HTTP ({@code GET}, {@code Accept: text/event-stream}) on the
 * JDK {@link HttpClient}. A daemon reader thread parses the stream ({@link SseParser}); events whose type is in the
 * filter (all, when the filter is empty) go to the inbox. No automatic reconnect.
 */
public final class SseConnection extends StreamConnection {

    private final List<String> events;
    private volatile InputStream body;
    private volatile Thread reader;
    private volatile boolean closing;

    private SseConnection(String name, List<String> events, int maxMessages) {
        super("sse", name, maxMessages);
        this.events = events == null ? new ArrayList<String>() : new ArrayList<String>(events);
    }

    static SseConnection open(HttpClient client, String name, String url, List<String[]> headers, List<String> events,
            long timeoutMs, int maxMessages) {
        SseConnection c = new SseConnection(name, events, maxMessages);
        URI uri;
        String l = url == null ? "" : url.trim().toLowerCase(Locale.ROOT);
        if (!l.startsWith("http://") && !l.startsWith("https://")) {
            throw new StreamExpectationError("sse subscribe " + name + ": an SSE URL must start with http:// or https:// ("
                    + SecretMask.url(url) + ")", c.transcript);
        }
        try {
            uri = URI.create(url.trim());
        } catch (IllegalArgumentException e) {
            throw new StreamExpectationError("sse subscribe " + name + ": invalid URL " + SecretMask.url(url), c.transcript);
        }
        List<String> secrets = checkHeaders("sse subscribe " + name, headers, c.transcript);
        HttpRequest.Builder b = HttpRequest.newBuilder(uri).GET();
        boolean accept = false;
        StringBuilder hs = new StringBuilder();
        if (headers != null) {
            for (String[] h : headers) {
                if (restricted(h[0])) {
                    c.transcript.info(skipNote(h[0]));
                    continue;
                }
                try {
                    b.header(h[0], h[1]);
                    accept |= h[0].equalsIgnoreCase("Accept");
                    hs.append(hs.length() == 0 ? "" : ", ").append(h[0]).append(": ").append(SecretMask.header(h[0], h[1]));
                } catch (IllegalArgumentException e) {
                    c.transcript.info(skipNote(h[0]));
                }
            }
        }
        if (!accept) b.header("Accept", "text/event-stream");
        b.header("Cache-Control", "no-cache");
        c.transcript.info("subscribe " + SecretMask.url(uri.toString()) + (c.events.isEmpty() ? "" : " events " + c.events)
                + (hs.length() == 0 ? "" : " headers {" + hs + "}"));
        CompletableFuture<HttpResponse<InputStream>> f = client.sendAsync(b.build(), HttpResponse.BodyHandlers.ofInputStream());
        HttpResponse<InputStream> resp;
        try {
            resp = f.get(Math.max(1, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            f.cancel(true);
            c.transcript.info("no response within " + timeoutMs + "ms");
            throw new StreamExpectationError("sse subscribe " + name + ": no response within " + timeoutMs + "ms", c.transcript);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            f.cancel(true);
            throw new StreamExpectationError("sse subscribe " + name + ": interrupted", c.transcript, e);
        } catch (ExecutionException e) {
            Throwable t = e.getCause() == null ? e : e.getCause();
            c.transcript.info("subscribe failed: " + SecretMask.redact(String.valueOf(t), secrets));
            throw new StreamExpectationError("sse subscribe " + name + " failed: " + WsConnection.describe(t, secrets), c.transcript);
        }
        String ct = resp.headers().firstValue("Content-Type").orElse("");
        if (resp.statusCode() != 200 || !ct.toLowerCase(Locale.ROOT).startsWith("text/event-stream")) {
            String peek = peek(resp.body(), 2048);
            c.transcript.info("HTTP " + resp.statusCode() + " " + ct + (peek.isEmpty() ? "" : " " + peek));
            throw new StreamExpectationError("sse subscribe " + name + ": expected HTTP 200 text/event-stream, got HTTP "
                    + resp.statusCode() + (ct.isEmpty() ? "" : " " + ct), c.transcript);
        }
        c.transcript.info("open HTTP 200");
        c.body = resp.body();
        Thread t = new Thread(c::readLoop, "gatf-sse-" + name);
        t.setDaemon(true);
        c.reader = t;
        t.start();
        return c;
    }

    private void readLoop() {
        SseParser p = new SseParser();
        try (InputStreamReader r = new InputStreamReader(body, StandardCharsets.UTF_8)) {
            p.readAll(r, SseParser.DEFAULT_MAX_LINE_CHARS, m -> {
                if (events.isEmpty() || events.contains(m.event)) {
                    transcript.received("[" + m.event + "] " + m.data);
                    inbox.add(m);
                } else {
                    transcript.info("skipped [" + m.event + "] (not subscribed)");
                }
            });
            transcript.info(closing ? "closed" : "stream ended by server");
            inbox.closed(null, closing ? "closed" : "end of stream");
        } catch (IOException e) {
            if (closing) {
                transcript.info("closed");
                inbox.closed(null, "closed");
            } else {
                transcript.info("stream error " + e.getClass().getSimpleName());
                inbox.failed(e);
            }
        } catch (RuntimeException e) {
            transcript.info("stream error " + e.getClass().getSimpleName());
            inbox.failed(e);
        }
    }

    private static String peek(InputStream in, int max) {
        try (InputStream i = in) {
            byte[] b = i.readNBytes(max);
            return new String(b, StandardCharsets.UTF_8).replace("\r", " ").replace("\n", " ").trim();
        } catch (IOException e) {
            return "";
        }
    }

    @Override
    public void send(String text, long timeoutMs) {
        throw new StreamExpectationError("sse " + name + ": SSE is receive-only (use an API call to send)", transcript);
    }

    @Override
    public void close(Integer code, String reason, long timeoutMs) {
        closing = true;
        InputStream b = body;
        try {
            if (b != null) b.close();
        } catch (IOException e) {
            // closing anyway
        }
        Thread t = reader;
        if (t != null) {
            t.interrupt();
            try {
                t.join(Math.max(1, timeoutMs));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
        inbox.closed(null, "closed");
    }

    @Override
    public void abort() {
        try {
            close(null, null, 1000L);
        } catch (Exception e) {
            // never throws
        }
    }
}
