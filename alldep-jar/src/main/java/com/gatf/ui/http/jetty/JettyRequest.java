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
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Request;

import com.gatf.ui.http.FormDecoder;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.Method;

/** Δ220: a Jetty core {@link Request} behind the GATF seam. */
final class JettyRequest implements GatfRequest {

    /** A form body larger than this is not parsed into parameters (Grizzly's default max form post size). */
    static final int MAX_FORM_BYTES = 2 * 1024 * 1024;

    private final Request request;
    private final String contextPath;
    private final Method method;
    private Map<String, List<String>> query;
    private Map<String, List<String>> form;
    private InputStream body;

    JettyRequest(Request request, String contextPath) {
        this.request = request;
        this.contextPath = contextPath;
        this.method = Method.valueOf(request.getMethod());
    }

    @Override
    public Method getMethod() {
        return method;
    }

    @Override
    public String getRequestURI() {
        String p = request.getHttpURI().getPath();
        return p == null ? "/" : p;
    }

    @Override
    public String getDecodedRequestURI() {
        String p = request.getHttpURI().getDecodedPath();
        return p == null ? FormDecoder.decodePath(getRequestURI(), StandardCharsets.UTF_8) : p;
    }

    @Override
    public String getContextPath() {
        return contextPath;
    }

    @Override
    public String getQueryString() {
        return request.getHttpURI().getQuery();
    }

    @Override
    public String getParameter(String name) {
        if (query == null) query = FormDecoder.parse(getQueryString(), StandardCharsets.UTF_8);
        List<String> v = query.get(name);
        if (v != null && !v.isEmpty()) return v.get(0);
        Map<String, List<String>> f = form();
        v = f.get(name);
        return v != null && !v.isEmpty() ? v.get(0) : null;
    }

    /** The urlencoded POST body as parameters, read once, unless the handler took the body stream first (as Grizzly). */
    private Map<String, List<String>> form() {
        if (form != null) return form;
        form = java.util.Collections.emptyMap();
        if (body != null || !Method.POST.equals(method)) return form;
        String ct = getContentType();
        if (ct == null || !ct.trim().toLowerCase(Locale.ROOT).startsWith("application/x-www-form-urlencoded")) return form;
        long len = getContentLengthLong();
        if (len > MAX_FORM_BYTES) return form;
        try {
            InputStream in = getInputStream();
            byte[] b = in.readNBytes(MAX_FORM_BYTES + 1);
            if (b.length <= MAX_FORM_BYTES) {
                form = FormDecoder.parse(new String(b, charsetOf(ct, StandardCharsets.UTF_8)), charsetOf(ct, StandardCharsets.UTF_8));
            }
        } catch (IOException | RuntimeException e) {
            // an unreadable form has no parameters
        }
        return form;
    }

    static Charset charsetOf(String contentType, Charset dflt) {
        if (contentType == null) return dflt;
        for (String part : contentType.split(";")) {
            String p = part.trim();
            if (p.toLowerCase(Locale.ROOT).startsWith("charset=")) {
                String cs = p.substring(8).trim().replace("\"", "");
                try {
                    return Charset.forName(cs);
                } catch (RuntimeException e) {
                    return dflt;
                }
            }
        }
        return dflt;
    }

    @Override
    public String getHeader(String name) {
        String v = request.getHeaders().get(name);
        if (v == null && "Host".equalsIgnoreCase(name)) {
            // HTTP/2 carries the host in the :authority pseudo-header, not in Host: the Host rule (UiGuard) reads it here
            String a = request.getHttpURI().getAuthority();
            if (a != null && !a.isEmpty()) v = a;
        }
        return v;
    }

    @Override
    public String getContentType() {
        return request.getHeaders().get("Content-Type");
    }

    @Override
    public long getContentLengthLong() {
        return request.getHeaders().getLongField("Content-Length");
    }

    /**
     * After the answer was sent: reads and drops what the handler left of the body, up to {@code max} bytes, then runs
     * {@code done}, so a client still sending it (a refused 413 upload, say) reads the answer instead of a reset
     * connection, as on Grizzly. It never blocks a thread: it reads what has arrived and asks Jetty to call back when
     * more does, so a client that stalls mid-body holds no worker (the idle timeout ends it). A larger rest, or an
     * {@code Expect: 100-continue} body nobody asked for, is left to Jetty, which then closes the connection.
     */
    void drainThen(long max, Runnable done) {
        long len = getContentLengthLong();
        boolean chunked = request.getHeaders().get("Transfer-Encoding") != null;
        boolean unasked;
        synchronized (this) {
            unasked = body == null && request.getHeaders().get("Expect") != null;
        }
        if ((len <= 0 && !chunked) || unasked) {
            done.run();
            return;
        }
        new Runnable() {
            long n;

            @Override
            public void run() {
                try {
                    while (true) {
                        Content.Chunk c = request.read();
                        if (c == null) {
                            request.demand(this);
                            return;
                        }
                        n += c.remaining();
                        boolean end = c.isLast() || Content.Chunk.isFailure(c);
                        c.release();
                        if (end || n >= max) break;
                    }
                } catch (RuntimeException e) {
                    // the client went away: nothing to drain
                }
                done.run();
            }
        }.run();
    }

    @Override
    public synchronized InputStream getInputStream() throws IOException {
        if (body == null) body = Content.Source.asInputStream(request);
        return body;
    }
}
