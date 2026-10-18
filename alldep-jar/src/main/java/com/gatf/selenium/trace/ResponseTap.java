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
package com.gatf.selenium.trace;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Δ212: the netapix side of {@link SessionFeature#RESPONSE_CAPTURE}. A transport reports every finished (CDP: paused)
 * response to the tap while an inspection is {@link #active()}, and hands over the body of the one it {@link #wants}.
 * The matching rules are the ones {@code SeleniumTest.initBrowser} applied to CDP {@code Fetch.requestPaused} before
 * Δ212, kept here as pure functions so both transports share them.
 */
public interface ResponseTap {

    /** An inspection is waiting (between a netapix step's pre and post halves). */
    boolean active();

    /** Every response seen while {@link #active()}, before matching (the "Captured Network Response" line). */
    default void seen(String requestId, Integer status) { }

    /** Whether this request is the one the inspection waits for. */
    boolean wants(String method, String url);

    /** The matching response: status, headers as sent, the content type without parameters (or null), the decoded body. */
    void onResponse(String requestId, Integer status, Map<String, String> headers, String mimeType, String body);

    /** The URL without its query string. */
    static String stripQuery(String url) {
        if (url == null) return null;
        int q = url.indexOf('?');
        return q != -1 ? url.substring(0, q) : url;
    }

    /** Same method and same URL without the query, both case-insensitively (the pre-Δ212 netapix rule). */
    static boolean sameEndpoint(String wantMethod, String wantUrl, String method, String url) {
        if (wantMethod == null || wantUrl == null || method == null || url == null) return false;
        return method.equalsIgnoreCase(wantMethod) && stripQuery(url).equalsIgnoreCase(stripQuery(wantUrl));
    }

    /** The Content-Type header (any case) without its parameters, or null. */
    static String mimeType(Map<String, String> headers) {
        if (headers == null) return null;
        String mime = null;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase("content-type") && e.getValue() != null) {
                mime = e.getValue();
                if (mime.indexOf(';') != -1) mime = mime.substring(0, mime.indexOf(';'));
            }
        }
        return mime;
    }

    /** A body as CDP or BiDi returns it: base64 is decoded as UTF-8 text. */
    static String decodeBody(String body, boolean base64) {
        if (body == null || !base64) return body;
        try {
            return new String(java.util.Base64.getDecoder().decode(body), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return body;
        }
    }
}
