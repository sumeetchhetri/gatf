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

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Δ220: an in-memory {@link GatfRequest} for tests (no server). */
public final class FakeRequest implements GatfRequest {

    private final Method method;
    private final String uri;
    private String query;
    private String contextPath = "";
    private final Map<String, String> headers = new LinkedHashMap<String, String>();
    private byte[] body = new byte[0];

    public FakeRequest(String method, String uri) {
        this.method = Method.valueOf(method);
        int q = uri.indexOf('?');
        this.uri = q < 0 ? uri : uri.substring(0, q);
        this.query = q < 0 ? null : uri.substring(q + 1);
    }

    public FakeRequest header(String k, String v) {
        headers.put(k.toLowerCase(Locale.ROOT), v);
        return this;
    }

    public FakeRequest query(String q) {
        this.query = q;
        return this;
    }

    public FakeRequest contextPath(String cp) {
        this.contextPath = cp;
        return this;
    }

    public FakeRequest body(String b) {
        this.body = b.getBytes(StandardCharsets.UTF_8);
        return this;
    }

    @Override
    public Method getMethod() {
        return method;
    }

    @Override
    public String getRequestURI() {
        return uri;
    }

    @Override
    public String getDecodedRequestURI() {
        return FormDecoder.decodePath(uri, StandardCharsets.UTF_8);
    }

    @Override
    public String getContextPath() {
        return contextPath;
    }

    @Override
    public String getQueryString() {
        return query;
    }

    @Override
    public String getParameter(String name) {
        List<String> v = FormDecoder.parse(query, StandardCharsets.UTF_8).get(name);
        return v == null || v.isEmpty() ? null : v.get(0);
    }

    @Override
    public String getHeader(String name) {
        return headers.get(name.toLowerCase(Locale.ROOT));
    }

    @Override
    public String getContentType() {
        return getHeader("Content-Type");
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public InputStream getInputStream() {
        return new ByteArrayInputStream(body);
    }
}
