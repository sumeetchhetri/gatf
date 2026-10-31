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
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicBoolean;

import org.eclipse.jetty.io.Content;
import org.eclipse.jetty.server.Response;
import org.eclipse.jetty.util.Callback;

import com.gatf.ui.http.CommitBuffer;
import com.gatf.ui.http.GatfResponse;

/**
 * Δ220: a Jetty core {@link Response} behind the GATF seam. The body goes through a {@link CommitBuffer}, so status and
 * headers can change until the first flush (or {@value #BUFFER} bytes), and a body known in full gets its exact
 * Content-Length.
 */
final class JettyResponse implements GatfResponse {

    static final int BUFFER = 64 * 1024;

    private final Response response;
    private final Callback callback;
    private final CommitBuffer out;
    private long declaredLength = -1;
    private Writer writer;
    private volatile boolean writerUsed;
    /** While true, a writer flush only empties the encoder into the buffer (completing must not commit early). */
    private volatile boolean completing;
    private volatile boolean suspended;
    private final AtomicBoolean completed = new AtomicBoolean();

    /** Drops what is left of the request body after the answer went out, then runs its argument (null: nothing to do). */
    private final java.util.function.Consumer<Runnable> drain;

    JettyResponse(Response response, Callback callback) {
        this(response, callback, null);
    }

    JettyResponse(Response response, Callback callback, java.util.function.Consumer<Runnable> drain) {
        this.response = response;
        this.callback = callback;
        this.drain = drain;
        this.out = new CommitBuffer(BUFFER, this::beforeCommit, Content.Sink.asOutputStream(response));
    }

    private void beforeCommit(boolean complete, long length) {
        if (writerUsed) {
            // as Grizzly: a body written through the writer states its charset, "type;charset=<cs>" (ISO-8859-1 by default)
            String ct = response.getHeaders().get("Content-Type");
            if (ct != null) response.getHeaders().put("Content-Type", writerContentType(ct));
        }
        if (complete) {
            if (length == 0 && declaredLength >= 0 && "HEAD".equals(response.getRequest().getMethod())) {
                response.getHeaders().put("Content-Length", Long.toString(declaredLength));   // HEAD states the GET length
            } else if (length > 0 || declaredLength >= 0 || !noBodyStatus()) response.getHeaders().put("Content-Length", Long.toString(length));
        } else if (declaredLength >= 0) {
            response.getHeaders().put("Content-Length", Long.toString(declaredLength));
        } else {
            response.getHeaders().remove("Content-Length");
        }
    }

    /** {@code "application/json; charset=utf-8"} -> {@code "application/json;charset=utf-8"}; no charset -> ISO-8859-1. */
    static String writerContentType(String ct) {
        String[] parts = ct.split(";");
        String cs = null;
        for (int i = 1; i < parts.length; i++) {
            String p = parts[i].trim();
            if (p.regionMatches(true, 0, "charset=", 0, 8)) cs = p.substring(8).trim();
        }
        return parts[0].trim() + ";charset=" + (cs == null || cs.isEmpty() ? "ISO-8859-1" : cs);
    }

    private boolean noBodyStatus() {
        int s = response.getStatus();
        return s == 204 || s == 304 || (s >= 100 && s < 200);
    }

    @Override
    public void setStatus(int status) {
        if (!out.isCommitted()) response.setStatus(status);
    }

    @Override
    public int getStatus() {
        return response.getStatus();
    }

    @Override
    public void setContentType(String contentType) {
        if (out.isCommitted()) return;
        if (contentType == null) response.getHeaders().remove("Content-Type");
        else response.getHeaders().put("Content-Type", contentType);
    }

    @Override
    public void setContentLength(int length) {
        setContentLengthLong(length);
    }

    @Override
    public void setContentLengthLong(long length) {
        if (!out.isCommitted()) declaredLength = length;
    }

    @Override
    public void setHeader(String name, String value) {
        if (out.isCommitted()) return;
        if ("Content-Length".equalsIgnoreCase(name)) {
            setContentLengthLong(value == null ? -1 : Long.parseLong(value.trim()));
        } else if (value == null) {
            response.getHeaders().remove(name);
        } else {
            response.getHeaders().put(name, value);
        }
    }

    @Override
    public void addHeader(String name, String value) {
        if (!out.isCommitted() && value != null) response.getHeaders().add(name, value);
    }

    @Override
    public String getHeader(String name) {
        return response.getHeaders().get(name);
    }

    @Override
    public OutputStream getOutputStream() {
        return out;
    }

    @Override
    public synchronized Writer getWriter() {
        if (writer == null) {
            Charset cs = JettyRequest.charsetOf(response.getHeaders().get("Content-Type"), StandardCharsets.ISO_8859_1);
            writer = new OutputStreamWriter(new WriterSink(), cs);
            writerUsed = true;
        }
        return writer;
    }

    @Override
    public void flush() throws IOException {
        Writer w;
        synchronized (this) {
            w = writer;
        }
        if (w != null) w.flush();
        else out.flush();
    }

    @Override
    public boolean isCommitted() {
        return out.isCommitted();
    }

    @Override
    public void suspend() {
        suspended = true;
    }

    @Override
    public void resume() {
        suspended = false;
        complete(null);
    }

    @Override
    public boolean isSuspended() {
        return suspended;
    }

    /** The writer's way to the buffer: a writer flush is a response flush, except while completing. */
    private final class WriterSink extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            out.write(b);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
        }

        @Override
        public void flush() throws IOException {
            if (!completing) out.flush();
        }
    }

    /** Before anything was sent: drops the buffered body so an error page can replace it. */
    boolean resetForError() {
        if (out.isCommitted()) return false;
        out.reset();
        synchronized (this) {
            writer = null;
        }
        writerUsed = false;
        declaredLength = -1;
        for (String h : new String[] {"Content-Type", "Content-Disposition", "Content-Encoding", "Content-Range", "Location", "ETag", "Last-Modified"}) {
            response.getHeaders().remove(h);
        }
        return true;
    }

    /** Ends the exchange once: sends what is buffered and completes Jetty's callback ({@code failure}: aborts it). */
    void complete(Throwable failure) {
        if (!completed.compareAndSet(false, true)) return;
        if (failure != null) {
            callback.failed(failure);
            return;
        }
        try {
            Writer w;
            synchronized (this) {
                w = writer;
            }
            completing = true;
            if (w != null) w.flush();
            out.close();
            if (drain != null) drain.accept(callback::succeeded);
            else callback.succeeded();
        } catch (Throwable t) {
            callback.failed(t);
        }
    }
}
