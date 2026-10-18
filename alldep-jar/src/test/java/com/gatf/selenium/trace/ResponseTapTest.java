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

import static org.assertj.core.api.Assertions.assertThat;

import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ212: the netapix matching rules both transports share (as initBrowser applied them to CDP Fetch before). */
class ResponseTapTest {

    @Test
    void endpointMatchIgnoresQueryAndCase() {
        assertThat(ResponseTap.stripQuery("http://h/a?b=1")).isEqualTo("http://h/a");
        assertThat(ResponseTap.stripQuery("http://h/a")).isEqualTo("http://h/a");
        assertThat(ResponseTap.stripQuery(null)).isNull();
        assertThat(ResponseTap.sameEndpoint("GET", "http://h/api/users?x=1", "get", "HTTP://H/api/users?page=2")).isTrue();
        assertThat(ResponseTap.sameEndpoint("POST", "http://h/api/users", "GET", "http://h/api/users")).isFalse();
        assertThat(ResponseTap.sameEndpoint("GET", "http://h/api/users", "GET", "http://h/api/users/1")).isFalse();
        assertThat(ResponseTap.sameEndpoint(null, "u", "GET", "u")).isFalse();
        assertThat(ResponseTap.sameEndpoint("GET", "u", "GET", null)).isFalse();
    }

    @Test
    void mimeTypeAndBody() {
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put("X-A", "1");
        h.put("content-TYPE", "application/json; charset=utf-8");
        assertThat(ResponseTap.mimeType(h)).isEqualTo("application/json");
        h.put("content-TYPE", "text/plain");
        assertThat(ResponseTap.mimeType(h)).isEqualTo("text/plain");
        assertThat(ResponseTap.mimeType(new LinkedHashMap<String, String>())).isNull();
        assertThat(ResponseTap.mimeType(null)).isNull();
        assertThat(ResponseTap.decodeBody("eyJhIjoxfQ==", true)).isEqualTo("{\"a\":1}");
        assertThat(ResponseTap.decodeBody("{\"a\":1}", false)).isEqualTo("{\"a\":1}");
        assertThat(ResponseTap.decodeBody(null, true)).isNull();
        assertThat(ResponseTap.decodeBody("%%%not base64", true)).isEqualTo("%%%not base64");
        assertThat(SessionLines.request("GET", "http://h/")).isEqualTo("Browser Network Request [GET]: http://h/");
        assertThat(SessionLines.response(200L, "http://h/")).isEqualTo("Browser Network Response [200]: http://h/");
        assertThat(SessionLines.response(null, "u")).isEqualTo("Browser Network Response [?]: u");
        assertThat(SessionLines.console("SEVERE", "x")).isEqualTo("Browser Console Log [SEVERE]: x");
    }
}
