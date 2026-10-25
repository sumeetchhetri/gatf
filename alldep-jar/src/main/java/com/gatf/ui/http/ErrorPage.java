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

import java.nio.charset.StandardCharsets;

/** Δ220: the server's own error pages (no route, a missing static file, a handler that threw): short, no stack trace. */
public final class ErrorPage {

    /** As the pages were labelled before (the body is ASCII either way). */
    public static final String CONTENT_TYPE = "text/html;charset=ISO-8859-1";

    private ErrorPage() {
    }

    public static byte[] html(int status) {
        String reason = HttpStatus.getHttpStatus(status).getReasonPhrase();
        String title = (status + " " + reason).trim();
        return ("<html><head><title>" + title + "</title></head><body><h1>" + title + "</h1></body></html>")
                .getBytes(StandardCharsets.ISO_8859_1);
    }

    /** Answers {@code status} with the page, unless something was sent already. */
    public static void send(GatfResponse response, int status) throws java.io.IOException {
        if (response.isCommitted()) return;
        byte[] b = html(status);
        response.setStatus(status);
        response.setContentType(CONTENT_TYPE);
        response.setContentLength(b.length);
        response.getOutputStream().write(b);
    }
}
