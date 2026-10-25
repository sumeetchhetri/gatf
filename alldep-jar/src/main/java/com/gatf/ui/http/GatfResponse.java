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

import java.io.IOException;
import java.io.OutputStream;
import java.io.Writer;

/**
 * Δ220: the response side of the GATF HTTP seam. Output is buffered: the status and headers can still change after a
 * write, until the buffer fills or {@link #flush()} is called (the response is then committed, as Grizzly did).
 */
public interface GatfResponse {

    void setStatus(int status);

    default void setStatus(HttpStatus status) {
        setStatus(status.getStatusCode());
    }

    int getStatus();

    void setContentType(String contentType);

    void setContentLength(int length);

    void setContentLengthLong(long length);

    void setHeader(String name, String value);

    void addHeader(String name, String value);

    /** The current value of a response header, or null. */
    String getHeader(String name);

    OutputStream getOutputStream() throws IOException;

    /** A writer in the charset of the content type ({@code ISO-8859-1} when it names none, as before). */
    Writer getWriter() throws IOException;

    /** Sends what was written so far (commits the response): for event streams. Fails once the client is gone. */
    void flush() throws IOException;

    boolean isCommitted();

    /** Keeps the response open after {@code service} returns, until {@link #resume()}: long-lived event streams. */
    void suspend();

    /** Ends a suspended response. Harmless when it is not suspended any more. */
    void resume();

    boolean isSuspended();
}
