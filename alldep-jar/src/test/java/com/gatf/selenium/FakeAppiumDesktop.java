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
package com.gatf.selenium;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.openqa.selenium.json.Json;

import com.sun.net.httpserver.HttpServer;

/**
 * Δ178 R2: a fake Appium 2 desktop server speaking W3C over real HTTP. It models one text control (Notepad's edit
 * box / TextEdit's text view): {@code POST element/value} appends to its text, {@code GET element/text} returns it.
 * Every request is recorded as {@code "METHOD /path body"} with the session id replaced by {@code :sid}. Endpoints the
 * desktop drivers do not implement (CSS values, pageLoad timeouts, URL, cookies, frames, alerts, print) answer a W3C
 * {@code unknown command} error, as the real drivers do.
 */
final class FakeAppiumDesktop implements AutoCloseable {

    static final String W3C_ELEMENT = "element-6066-11e4-a52e-4f735466cecf";

    final HttpServer server;
    final List<String> requests = Collections.synchronizedList(new ArrayList<String>());
    final StringBuilder text = new StringBuilder();
    final String platformName, automationName;
    /** Every element search as {@code using=value}, prefixed {@code el-1 } when scoped to an element. */
    final List<String> finds = Collections.synchronizedList(new ArrayList<String>());
    /** Locator values ({@code using=value}) that find nothing. */
    final List<String> missing = Collections.synchronizedList(new ArrayList<String>());

    FakeAppiumDesktop(String platformName, String automationName) throws Exception {
        this.platformName = platformName;
        this.automationName = automationName;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", ex -> {
            String body = new String(ex.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String m = ex.getRequestMethod();
            String path = ex.getRequestURI().getPath().replace("/session/desk-1", "/session/:sid");
            requests.add(m + " " + path + " " + body.replaceAll("\\s+", ""));
            Object value = null;
            int code = 200;
            if (path.contains("/css/") || (path.endsWith("/timeouts") && body.contains("pageLoad")) || path.endsWith("/url")
                    || path.contains("/cookie") || path.contains("/frame") || path.contains("/alert") || path.endsWith("/print")) {
                // what a desktop driver does not implement (WinAppDriver / Mac2): a W3C error, so GATF must not depend on it
                code = 404;
                value = error("unknown command", "Unhandled endpoint: " + path);
            } else if (m.equals("POST") && path.equals("/session")) {
                Map<String, Object> caps = new java.util.LinkedHashMap<String, Object>();
                caps.put("platformName", platformName);
                caps.put("automationName", automationName);
                Map<String, Object> v = new java.util.LinkedHashMap<String, Object>();
                v.put("sessionId", "desk-1");
                v.put("capabilities", caps);
                value = v;
            } else if (m.equals("POST") && (path.endsWith("/element") || path.endsWith("/elements"))) {
                Map<String, Object> q = new Json().toType(body, Json.MAP_TYPE);
                boolean none = missing.contains(q.get("using") + "=" + q.get("value"));
                finds.add((path.contains("/element/") ? "el-1 " : "") + q.get("using") + "=" + q.get("value"));
                Map<String, Object> el = Collections.<String, Object>singletonMap(W3C_ELEMENT, "el-1");
                if (path.endsWith("/elements")) {
                    value = none ? Collections.emptyList() : Collections.singletonList(el);
                } else if (none) {
                    code = 404;
                    value = error("no such element", "An element could not be located");
                } else {
                    value = el;
                }
            } else if (m.equals("POST") && path.endsWith("/value")) {
                Map<String, Object> q = new Json().toType(body, Json.MAP_TYPE);
                synchronized (text) { text.append(String.valueOf(q.get("text"))); }
            } else if (m.equals("POST") && path.endsWith("/clear")) {
                synchronized (text) { text.setLength(0); }
            } else if (m.equals("GET") && path.endsWith("/text")) {
                synchronized (text) { value = text.toString(); }
            } else if (m.equals("GET") && (path.endsWith("/displayed") || path.endsWith("/enabled"))) {
                value = Boolean.TRUE;
            } else if (m.equals("GET") && path.contains("/attribute/")) {
                value = "attr:" + path.substring(path.lastIndexOf('/') + 1);
            } else if (m.equals("GET") && path.endsWith("/screenshot")) {
                value = PNG_1x1;
            } else if (m.equals("GET") && path.endsWith("/rect")) {
                Map<String, Object> r = new java.util.LinkedHashMap<String, Object>();
                r.put("x", 10); r.put("y", 20); r.put("width", 300); r.put("height", 200);
                value = r;
            } else if (m.equals("GET") && path.endsWith("/window/handles")) {
                value = Collections.singletonList("0x0001");
            }
            byte[] out = new Json().toJson(Collections.singletonMap("value", value)).getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            ex.sendResponseHeaders(code, out.length);
            ex.getResponseBody().write(out);
            ex.close();
        });
        server.start();
    }

    private static Map<String, Object> error(String error, String message) {
        Map<String, Object> e = new java.util.LinkedHashMap<String, Object>();
        e.put("error", error);
        e.put("message", message);
        return e;
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    /** Requests whose "METHOD /path" starts with the prefix. */
    List<String> matching(String prefix) {
        List<String> r = new ArrayList<String>();
        synchronized (requests) {
            for (String q : requests) if (q.startsWith(prefix)) r.add(q);
        }
        return r;
    }

    @Override
    public void close() {
        server.stop(0);
    }

    static final String PNG_1x1 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==";
}
