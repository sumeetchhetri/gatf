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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

/**
 * Δ220: the response body buffer. Bytes stay in memory until {@code limit} is passed or {@link #flush()} is called,
 * so a handler can still set the status and headers after writing (Grizzly's output buffer worked the same way).
 * {@link Hook#beforeCommit} runs once, just before the first byte goes to the network, and tells whether the whole body
 * is known (then its exact length). Pure: the network side is any {@link OutputStream}.
 */
public final class CommitBuffer extends OutputStream {

    public interface Hook {
        /** {@code complete}: the handler is done and {@code length} is the whole body. */
        void beforeCommit(boolean complete, long length) throws IOException;
    }

    private final int limit;
    private final Hook hook;
    private final OutputStream network;
    private ByteArrayOutputStream buf = new ByteArrayOutputStream();
    private boolean committed;
    private boolean closed;

    public CommitBuffer(int limit, Hook hook, OutputStream network) {
        this.limit = limit;
        this.hook = hook;
        this.network = network;
    }

    public synchronized boolean isCommitted() {
        return committed;
    }

    /** Drops what is buffered (before commit only), e.g. to send an error page instead. */
    public synchronized void reset() {
        if (!committed) buf.reset();
    }

    public synchronized long buffered() {
        return committed ? 0 : buf.size();
    }

    @Override
    public void write(int b) throws IOException {
        write(new byte[] {(byte) b}, 0, 1);
    }

    @Override
    public synchronized void write(byte[] b, int off, int len) throws IOException {
        if (closed) throw new IOException("response already completed");
        if (!committed) {
            if (buf.size() + len <= limit) {
                buf.write(b, off, len);
                return;
            }
            commit(false);
        }
        network.write(b, off, len);
    }

    private void commit(boolean complete) throws IOException {
        committed = true;
        byte[] pending = buf.toByteArray();
        buf = null;
        hook.beforeCommit(complete, pending.length);
        if (pending.length > 0) network.write(pending);
    }

    /** Commits and sends everything written so far. */
    @Override
    public synchronized void flush() throws IOException {
        if (closed) throw new IOException("response already completed");
        if (!committed) commit(false);
        network.flush();
    }

    /** Completes the body (commits with the exact length when nothing was sent yet) and closes the network side. */
    @Override
    public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        if (!committed) commit(true);
        network.close();
    }
}
