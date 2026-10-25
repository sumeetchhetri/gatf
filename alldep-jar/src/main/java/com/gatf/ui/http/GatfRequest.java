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
import java.io.InputStream;

/**
 * Δ220: the request side of the GATF HTTP seam: exactly what the {@code com.gatf.ui} handlers read. No server types.
 */
public interface GatfRequest {

    Method getMethod();

    /** The path as sent (still percent-encoded), without the query string. */
    String getRequestURI();

    /** {@link #getRequestURI()} percent-decoded (UTF-8). */
    String getDecodedRequestURI();

    /** The prefix the handler was registered under ({@code "/api"}), or {@code ""} for the root handler. */
    String getContextPath();

    /** The raw query string, or null when the URL has none. */
    String getQueryString();

    /**
     * The first value of a query parameter, else of an {@code application/x-www-form-urlencoded} POST body field (read
     * on first use, unless the body stream was taken already). UTF-8. Null when absent.
     */
    String getParameter(String name);

    /** The first value of a header (case-insensitive name), or null. */
    String getHeader(String name);

    String getContentType();

    /** The declared body length, or -1 when unknown (chunked) or absent. */
    long getContentLengthLong();

    default int getContentLength() {
        long l = getContentLengthLong();
        return l > Integer.MAX_VALUE ? -1 : (int) l;
    }

    /** The request body. */
    InputStream getInputStream() throws IOException;
}
