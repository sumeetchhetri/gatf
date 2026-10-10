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
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.sun.net.httpserver.HttpServer;

/**
 * Δ208 BiDi-only transport re-check. Measures, on a real browser, whether WebDriver BiDi can serve each
 * {@code Capability} that GATF's CdpTransport provides today, plus the other CDP calls GATF makes outside the
 * trace package (contexts, emulation, cookies, file upload, preload scripts, insecure certs).
 *
 * JDK 21 only, like tools/gen-docs and tools/feature-matrix: a single-file program, no build, no classpath, no
 * Selenium. It speaks the protocols directly (W3C classic over HTTP, BiDi and CDP over WebSocket), so a result
 * describes the browser + driver, not a client binding.
 *
 * <pre>
 *   java tools/bidi-probe/BidiProbe.java probe --browser chrome|edge|firefox|safari [options]
 *   java tools/bidi-probe/BidiProbe.java table results/*.json      # merge runs into one Markdown table
 *   java tools/bidi-probe/BidiProbe.java selftest [--repo .]       # offline checks (no browser)
 * </pre>
 * See tools/bidi-probe/README.md.
 */
public final class BidiProbe {

    static final String VERSION = "1";
    static final String MARK = "gatf-bidi-probe";

    // ------------------------------------------------------------------ outcomes

    enum St {
        YES("yes"), ACCEPTED("accepted"), PARTIAL("partial"), NO("no"), ERROR("error"), NONE("none"), NA("n/a");
        final String label;
        St(String l) { label = l; }
        static St of(String s) { for (St x : values()) if (x.label.equals(s)) return x; return ERROR; }
    }

    record Outcome(St st, String note) {
        static Outcome yes(String n) { return new Outcome(St.YES, n); }
        static Outcome partial(String n) { return new Outcome(St.PARTIAL, n); }
        Map<String, Object> json() { Map<String, Object> m = new LinkedHashMap<>(); m.put("status", st.label); m.put("note", note == null ? "" : note); return m; }
        static Outcome from(Object o) {
            if (!(o instanceof Map<?, ?> m)) return null;
            return new Outcome(St.of(String.valueOf(m.get("status"))), String.valueOf(m.get("note")));
        }
    }

    /** A protocol error reply (BiDi {@code error} string or CDP {@code error.message}). */
    static final class ProtoError extends RuntimeException {
        private static final long serialVersionUID = 1L;
        final String code;
        ProtoError(String code, String msg) { super(code + ": " + msg); this.code = code; }
    }

    /** Maps a failure to an outcome: an unknown or unsupported command is "no", anything else is "error". */
    static Outcome classify(Throwable t) {
        if (t instanceof ProtoError p) {
            String c = p.code == null ? "" : p.code.toLowerCase(Locale.ROOT);
            String m = String.valueOf(p.getMessage()).toLowerCase(Locale.ROOT);
            boolean argError = c.equals("invalid argument") || c.equals("-32602") || c.equals("javascript error");
            if (c.equals("unknown command") || c.equals("unsupported operation") || c.equals("-32601")
                    || (!argError && (m.contains("unknown command") || m.contains("wasn't found") || m.contains("method not found"))))
                return new Outcome(St.NO, short1(p.getMessage()));
            return new Outcome(St.ERROR, short1(p.getMessage()));
        }
        if (t instanceof java.util.concurrent.TimeoutException) return new Outcome(St.ERROR, "timeout");
        return new Outcome(St.ERROR, short1(t.getClass().getSimpleName() + ": " + t.getMessage()));
    }

    static String short1(String s) {
        if (s == null) return "";
        s = s.replaceAll("\\s+", " ").trim();
        return s.length() > 160 ? s.substring(0, 157) + "..." : s;
    }

    // ------------------------------------------------------------------ catalogue

    /** One row of the table: a Capability (or another CDP use), what GATF calls on CDP, what BiDi offers. */
    record Probe(String id, String capability, String cdpToday, String bidiPlan, boolean cdpOnly) {}

    static final List<Probe> CATALOGUE = List.of(
        new Probe("NETWORK", "NETWORK", "Network.* events (DevTools listeners)", "network.beforeRequestSent / responseCompleted", false),
        new Probe("CONSOLE", "CONSOLE", "Runtime.consoleAPICalled / Log.entryAdded", "log.entryAdded", false),
        new Probe("DOM_SNAPSHOT", "DOM_SNAPSHOT", "page script (protocol-agnostic)", "script.evaluate (outerHTML)", false),
        new Probe("SCREENSHOT", "SCREENSHOT", "classic screenshot", "browsingContext.captureScreenshot", false),
        new Probe("RESPONSE_BODY", "RESPONSE_BODY", "Network.getResponseBody", "network.addDataCollector + getData", false),
        new Probe("SCREENCAST", "SCREENCAST", "Page.startScreencast (pushed JPEG frames)", "browsingContext.startScreencast (file) / polled captureScreenshot", false),
        new Probe("METRICS", "METRICS", "Performance.getMetrics", "script.evaluate (performance.memory, DOM counts)", false),
        new Probe("CPU_PROFILE", "CPU_PROFILE", "Profiler.start / stop", "no spec command", true),
        new Probe("COVERAGE", "COVERAGE", "Profiler.startPreciseCoverage + CSS.startRuleUsageTracking", "no spec command", true),
        new Probe("PRINT_PDF", "PRINT_PDF", "Page.printToPDF", "browsingContext.print", false),
        new Probe("ROUTE", "ROUTE", "Fetch.enable / requestPaused / fulfill", "network.addIntercept (contexts) + provideResponse", false),
        new Probe("ROUTE_RESPONSE_STAGE", "ROUTE", "Fetch response stage + Fetch.getResponseBody (netapix)", "addIntercept responseStarted + continueResponse (+ getData)", false),
        new Probe("DOM_SNAPSHOT_RICH", "DOM_SNAPSHOT_RICH", "DOMSnapshot.captureSnapshot (pierces closed shadow roots)", "script.evaluate serialization includeShadowTree=all", false),
        new Probe("PAGE_VITALS", "-", "Page.addScriptToEvaluateOnNewDocument + Runtime.addBinding", "script.addPreloadScript + channel (script.message)", false),
        new Probe("USER_CONTEXTS", "-", "Target.createBrowserContext (ContextOps)", "browser.createUserContext + browsingContext.create", false),
        new Probe("INSECURE_CERTS", "-", "Security.setIgnoreCertificateErrors", "browser.createUserContext acceptInsecureCerts", false),
        new Probe("EMU_VIEWPORT", "-", "Emulation.setDeviceMetricsOverride", "browsingContext.setViewport (+devicePixelRatio)", false),
        new Probe("EMU_USER_AGENT", "-", "Emulation.setUserAgentOverride", "emulation.setUserAgentOverride", false),
        new Probe("EMU_GEOLOCATION", "-", "Emulation.setGeolocationOverride + Browser.grantPermissions", "emulation.setGeolocationOverride + permissions.setPermission", false),
        new Probe("EMU_LOCALE", "-", "Emulation.setLocaleOverride", "emulation.setLocaleOverride", false),
        new Probe("EMU_TIMEZONE", "-", "Emulation.setTimezoneOverride", "emulation.setTimezoneOverride", false),
        new Probe("EMU_TOUCH", "-", "Emulation.setTouchEmulationEnabled", "emulation.setTouchOverride", false),
        new Probe("EMU_OFFLINE", "-", "Network.emulateNetworkConditions", "emulation.setNetworkConditions", false),
        new Probe("EMU_PERMISSIONS", "-", "Browser.grantPermissions / resetPermissions", "permissions.setPermission (grant, then back to prompt)", false),
        new Probe("CACHE_DISABLE", "-", "Network.setCacheDisabled (every Chromium session, SeleniumTest)", "network.setCacheBehavior bypass", false),
        new Probe("TAB_EVENTS", "-", "Target.targetCreated / targetDestroyed (SeleniumTest tab tracking)", "browsingContext.contextCreated / contextDestroyed", false),
        new Probe("COOKIES", "-", "Network.getAllCookies / setCookies / deleteCookies (BrowserState, BrowserSession)", "storage.getCookies / setCookie / deleteCookies", false),
        new Probe("FILE_UPLOAD", "-", "DOM.setFileInputFiles", "input.setFiles", false));

    /** The Capability constants in Capability.java, in order. */
    static List<String> capabilityConstants(Path capabilityJava) throws IOException {
        String src = Files.readString(capabilityJava, StandardCharsets.UTF_8);
        int a = src.indexOf("enum Capability"), b = src.indexOf('{', a), e = src.indexOf('}', b);
        String body = src.substring(b + 1, e).replaceAll("//[^\\n]*", "").replaceAll("/\\*.*?\\*/", "");
        List<String> out = new ArrayList<>();
        for (String p : body.split("[,;]")) { p = p.trim(); if (p.matches("[A-Z_][A-Z0-9_]*")) out.add(p); }
        return out;
    }

    // ------------------------------------------------------------------ JSON (minimal, no dependency)

    static final class Json {
        private final String s; private int i, depth;
        private Json(String s) { this.s = s; }
        static Object parse(String s) { Json j = new Json(s); j.ws(); Object v = j.val(); j.ws(); if (j.i != s.length()) throw j.err("trailing data"); return v; }
        private IllegalArgumentException err(String m) { return new IllegalArgumentException("json: " + m + " at " + i); }
        private void ws() { while (i < s.length() && Character.isWhitespace(s.charAt(i))) i++; }
        private Object val() {
            if (i >= s.length()) throw err("eof");
            char c = s.charAt(i);
            if ((c == '{' || c == '[') && ++depth > 512) throw err("nesting too deep");
            if (c == '{' || c == '[') { try { return container(c); } finally { depth--; } }
            switch (c) {
                case '"': return str();
                case 't': lit("true"); return Boolean.TRUE;
                case 'f': lit("false"); return Boolean.FALSE;
                case 'n': lit("null"); return null;
                default: return num();
            }
        }
        private Object container(char c) {
            if (c == '{') { i++; Map<String, Object> m = new LinkedHashMap<>(); ws(); if (peek('}')) { i++; return m; }
                for (;;) { ws(); String k = str(); ws(); expect(':'); ws(); m.put(k, val()); ws(); if (peek(',')) { i++; continue; } expect('}'); return m; } }
            i++; List<Object> l = new ArrayList<>(); ws(); if (peek(']')) { i++; return l; }
            for (;;) { ws(); l.add(val()); ws(); if (peek(',')) { i++; continue; } expect(']'); return l; }
        }
        private boolean peek(char c) { return i < s.length() && s.charAt(i) == c; }
        private void expect(char c) { if (!peek(c)) throw err("expected " + c); i++; }
        private void lit(String w) { if (!s.startsWith(w, i)) throw err("expected " + w); i += w.length(); }
        private Object num() {
            int st = i; if (peek('-')) i++;
            while (i < s.length() && "0123456789.eE+-".indexOf(s.charAt(i)) >= 0) i++;
            String t = s.substring(st, i);
            if (!t.matches("-?(0|[1-9]\\d*)(\\.\\d+)?([eE][+-]?\\d+)?")) throw err("bad number " + t);
            if (t.matches("-?\\d+")) { try { return Long.parseLong(t); } catch (NumberFormatException big) { return new java.math.BigInteger(t); } }
            return Double.parseDouble(t);
        }
        private String str() {
            expect('"'); StringBuilder b = new StringBuilder();
            while (true) {
                if (i >= s.length()) throw err("unterminated string");
                char c = s.charAt(i++);
                if (c == '"') return b.toString();
                if (c < 0x20) throw err("raw control character in string");
                if (c != '\\') { b.append(c); continue; }
                if (i >= s.length()) throw err("bad escape");
                char e = s.charAt(i++);
                switch (e) {
                    case 'n': b.append('\n'); break; case 't': b.append('\t'); break; case 'r': b.append('\r'); break;
                    case 'b': b.append('\b'); break; case 'f': b.append('\f'); break;
                    case 'u': if (i + 4 > s.length() || !s.substring(i, i + 4).matches("[0-9a-fA-F]{4}")) throw err("bad \\u"); b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                    case '"': case '\\': case '/': b.append(e); break;
                    default: throw err("bad escape \\" + e);
                }
            }
        }
        static String write(Object o) { StringBuilder b = new StringBuilder(); write(b, o, "", false); return b.toString(); }
        static String pretty(Object o) { StringBuilder b = new StringBuilder(); write(b, o, "", true); return b.append('\n').toString(); }
        private static void write(StringBuilder b, Object o, String ind, boolean pretty) {
            String nl = pretty ? "\n" : "", in2 = pretty ? ind + "  " : "";
            if (o == null) b.append("null");
            else if (o instanceof String str) quote(b, str);
            else if (o instanceof Boolean || o instanceof Long || o instanceof Integer || o instanceof java.math.BigInteger) b.append(o);
            else if (o instanceof Number n && (Double.isNaN(n.doubleValue()) || Double.isInfinite(n.doubleValue()))) b.append("null");
            else if (o instanceof Number n) { double d = n.doubleValue(); b.append(d == Math.rint(d) && Math.abs(d) < 1e15 ? String.valueOf((long) d) : String.valueOf(d)); }
            else if (o instanceof Map<?, ?> m) {
                if (m.isEmpty()) { b.append("{}"); return; }
                b.append('{').append(nl); int k = 0;
                for (Map.Entry<?, ?> e : m.entrySet()) { if (k++ > 0) b.append(',').append(nl); b.append(in2); quote(b, String.valueOf(e.getKey())); b.append(pretty ? ": " : ":"); write(b, e.getValue(), in2, pretty); }
                b.append(nl).append(pretty ? ind : "").append('}');
            } else if (o instanceof List<?> l) {
                if (l.isEmpty()) { b.append("[]"); return; }
                b.append('[').append(nl); int k = 0;
                for (Object e : l) { if (k++ > 0) b.append(',').append(nl); b.append(in2); write(b, e, in2, pretty); }
                b.append(nl).append(pretty ? ind : "").append(']');
            } else quote(b, String.valueOf(o));
        }
        private static void quote(StringBuilder b, String s) {
            b.append('"');
            for (int k = 0; k < s.length(); k++) {
                char c = s.charAt(k);
                switch (c) {
                    case '"': b.append("\\\""); break; case '\\': b.append("\\\\"); break;
                    case '\n': b.append("\\n"); break; case '\r': b.append("\\r"); break; case '\t': b.append("\\t"); break;
                    default: if (c < 0x20 || c == 0x2028 || c == 0x2029) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
                }
            }
            b.append('"');
        }
    }

    static Map<String, Object> m(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k + 1 < kv.length; k += 2) m.put((String) kv[k], kv[k + 1]);
        return m;
    }

    @SuppressWarnings("unchecked")
    static Object at(Object o, String path) {
        for (String p : path.split("\\.")) {
            if (o instanceof Map<?, ?> mm) o = ((Map<String, Object>) mm).get(p);
            else if (o instanceof List<?> l && p.matches("\\d+")) o = Integer.parseInt(p) < l.size() ? l.get(Integer.parseInt(p)) : null;
            else return null;
        }
        return o;
    }

    static String str(Object o, String path) { Object v = at(o, path); return v == null ? null : String.valueOf(v); }

    // ------------------------------------------------------------------ WebSocket JSON-RPC (BiDi and CDP)

    /** One WebSocket speaking id-correlated JSON messages; BiDi and CDP share the framing, not the error shape. */
    static final class Rpc implements AutoCloseable {
        final String name; final WebSocket ws;
        final AtomicLong ids = new AtomicLong();
        final Map<Long, CompletableFuture<Map<String, Object>>> pending = new ConcurrentHashMap<>();
        final List<Map<String, Object>> events = new CopyOnWriteArrayList<>();
        final List<Consumer<Map<String, Object>>> hooks = new CopyOnWriteArrayList<>();
        final String sessionId;   // CDP flat session (null for a page socket / BiDi)

        private Rpc(String name, WebSocket ws, String sessionId) { this.name = name; this.ws = ws; this.sessionId = sessionId; }

        static Rpc open(String name, String url) throws Exception {
            StringBuilder buf = new StringBuilder();
            Rpc[] self = new Rpc[1];
            WebSocket.Listener l = new WebSocket.Listener() {
                @Override public java.util.concurrent.CompletionStage<?> onText(WebSocket w, CharSequence data, boolean last) {
                    buf.append(data);
                    try { if (last) { String msg = buf.toString(); buf.setLength(0); if (self[0] != null) self[0].onMessage(msg); } }
                    catch (Throwable ignored) { }
                    finally { w.request(1); }
                    return null;
                }
                @Override public void onError(WebSocket w, Throwable e) {
                    if (self[0] != null) self[0].pending.values().forEach(f -> f.completeExceptionally(e));
                }
            };
            WebSocket ws = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build().newWebSocketBuilder()
                    .connectTimeout(Duration.ofSeconds(10)).buildAsync(URI.create(url), l).get(15, TimeUnit.SECONDS);
            Rpc r = new Rpc(name, ws, null);
            self[0] = r;
            return r;
        }

        @SuppressWarnings("unchecked")
        void onMessage(String text) {
            Map<String, Object> msg;
            try { msg = (Map<String, Object>) Json.parse(text); } catch (RuntimeException | StackOverflowError e) { return; }
            Object id = msg.get("id");
            if (id instanceof Number n && (msg.containsKey("result") || msg.containsKey("error") || "success".equals(msg.get("type")))) {
                CompletableFuture<Map<String, Object>> f = pending.remove(n.longValue());
                if (f != null) f.complete(msg);
                return;
            }
            if (msg.containsKey("method")) { events.add(msg); for (Consumer<Map<String, Object>> h : hooks) { try { h.accept(msg); } catch (Throwable ignored) { } } }
        }

        CompletableFuture<Map<String, Object>> sendAsync(String method, Map<String, Object> params) {
            long id = ids.incrementAndGet();
            CompletableFuture<Map<String, Object>> f = new CompletableFuture<>();
            pending.put(id, f);
            f.whenComplete((r, t) -> pending.remove(id));
            Map<String, Object> cmd = m("id", id, "method", method, "params", params == null ? m() : params);
            synchronized (ws) { ws.sendText(Json.write(cmd), true).join(); }
            return f;
        }

        /** Sends and waits; a protocol error becomes {@link ProtoError}. Returns the {@code result} map. */
        @SuppressWarnings("unchecked")
        Map<String, Object> send(String method, Map<String, Object> params) throws Exception {
            Map<String, Object> r;
            CompletableFuture<Map<String, Object>> f = sendAsync(method, params);
            try { r = f.get(30, TimeUnit.SECONDS); }
            catch (java.util.concurrent.TimeoutException te) { f.cancel(false); throw new ProtoError("timeout", method + " did not answer in 30 s"); }
            Object err = r.get("error");
            if (err instanceof String code) throw new ProtoError(code, String.valueOf(r.get("message")));
            if (err instanceof Map<?, ?> em) throw new ProtoError(String.valueOf(em.get("code")), String.valueOf(em.get("message")));
            Object res = r.get("result");
            return res instanceof Map<?, ?> ? (Map<String, Object>) res : m("value", res);
        }

        Map<String, Object> waitEvent(Predicate<Map<String, Object>> p, long ms) throws InterruptedException {
            long end = System.currentTimeMillis() + ms;
            while (System.currentTimeMillis() < end) {
                for (Map<String, Object> e : events) if (p.test(e)) return e;
                Thread.sleep(50);
            }
            return null;
        }

        @Override public void close() { try { ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").get(3, TimeUnit.SECONDS); } catch (Exception ignored) { } }
    }

    /** A CDP command sink: a direct page socket, or BiDi+ {@code goog:cdp.sendCommand} over the BiDi socket. */
    interface Cdp {
        Map<String, Object> send(String method, Map<String, Object> params) throws Exception;
        Map<String, Object> waitEvent(String cdpEvent, long ms) throws InterruptedException;
        void subscribe(String cdpEvent) throws Exception;
    }

    static Cdp directCdp(Rpc page) {
        return new Cdp() {
            public Map<String, Object> send(String method, Map<String, Object> params) throws Exception { return page.send(method, params); }
            public Map<String, Object> waitEvent(String ev, long ms) throws InterruptedException { return page.waitEvent(e -> ev.equals(e.get("method")), ms); }
            public void subscribe(String ev) { }
        };
    }

    static Cdp passthroughCdp(Rpc bidi, String context) throws Exception {
        String session = str(bidi.send("goog:cdp.getSession", m("context", context)), "session");
        if (session == null) throw new ProtoError("unknown error", "goog:cdp.getSession returned no session");
        return new Cdp() {
            public Map<String, Object> send(String method, Map<String, Object> params) throws Exception {
                Map<String, Object> r = bidi.send("goog:cdp.sendCommand", m("method", method, "params", params, "session", session));
                Object res = r.get("result");
                @SuppressWarnings("unchecked") Map<String, Object> mm = res instanceof Map<?, ?> ? (Map<String, Object>) res : m();
                return mm;
            }
            public Map<String, Object> waitEvent(String ev, long ms) throws InterruptedException {
                return bidi.waitEvent(e -> String.valueOf(e.get("method")).equals("goog:cdp." + ev)
                        || (String.valueOf(e.get("method")).startsWith("goog:cdp") && ev.equals(str(e, "params.event"))), ms);
            }
            public void subscribe(String ev) throws Exception { bidi.send("session.subscribe", m("events", List.of("goog:cdp." + ev))); }
        };
    }

    // ------------------------------------------------------------------ classic WebDriver over HTTP

    static final class Classic {
        final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        final String base; String session; Map<String, Object> caps = m();
        Classic(String base) { this.base = base.endsWith("/") ? base.substring(0, base.length() - 1) : base; }

        Object call(String verb, String path, Object body) throws Exception {
            HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(90))
                    .header("Content-Type", "application/json; charset=utf-8");
            b = verb.equals("GET") ? b.GET() : verb.equals("DELETE") ? b.DELETE()
                    : b.POST(HttpRequest.BodyPublishers.ofString(Json.write(body == null ? m() : body)));
            HttpResponse<String> r = http.send(b.build(), HttpResponse.BodyHandlers.ofString());
            Object v;
            try { v = r.body().isEmpty() ? null : at(Json.parse(r.body()), "value"); }
            catch (IllegalArgumentException notJson) {
                if (r.statusCode() >= 400) throw new ProtoError("unknown error", "HTTP " + r.statusCode() + ": " + short1(r.body()));
                throw notJson;
            }
            if (r.statusCode() >= 400) throw new ProtoError(String.valueOf(at(v, "error")), String.valueOf(at(v, "message")));
            return v;
        }
        @SuppressWarnings("unchecked")
        void newSession(Map<String, Object> alwaysMatch) throws Exception {
            Object v = call("POST", "/session", m("capabilities", m("alwaysMatch", alwaysMatch)));
            session = str(v, "sessionId");
            Object c = at(v, "capabilities");
            caps = c instanceof Map<?, ?> ? (Map<String, Object>) c : m();
        }
        Object s(String verb, String path, Object body) throws Exception { return call(verb, "/session/" + session + path, body); }
        void quit() { try { if (session != null) call("DELETE", "/session/" + session, null); } catch (Exception ignored) { } }
    }

    // ------------------------------------------------------------------ local test site

    static final String PAGE = "<!doctype html><html><head><title>" + MARK + "</title>"
        + "<style>.box{color:rgb(1,2,3);border:1px solid red}.unused{color:blue}</style></head>"
        + "<body><div id='gatf-probe-page' class='box'>gatf-probe-page</div>"
        + "<input id='file' type='file'><div id='host'></div>"
        + "<script>var h=document.getElementById('host').attachShadow({mode:'closed'});"
        + "h.innerHTML='<span>'+'gatf-probe-'+'closed-shadow</span>';"
        + "function gatfWork(n){var s=0;for(var i=0;i<n;i++)s+=Math.sqrt(i);return s;}</script>"
        + "</body></html>";

    static HttpServer site() throws IOException {
        HttpServer srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            byte[] body; String type;
            if (p.endsWith(".json")) { body = ("{\"marker\":\"" + MARK + "\",\"path\":\"" + p + "\"}").getBytes(StandardCharsets.UTF_8); type = "application/json"; }
            else if (p.equals("/favicon.ico")) { ex.sendResponseHeaders(404, -1); ex.close(); return; }
            else { body = PAGE.getBytes(StandardCharsets.UTF_8); type = "text/html; charset=utf-8"; }
            ex.getResponseHeaders().add("Content-Type", type);
            ex.getResponseHeaders().add("Cache-Control", "no-store");
            ex.sendResponseHeaders(200, body.length);
            ex.getResponseBody().write(body);
            ex.close();
        });
        srv.start();
        return srv;
    }

    // ------------------------------------------------------------------ the run

    static final class Ctx {
        Rpc bidi, cdpPage; String context; String base; Classic classic; Path tmp; boolean cleaned;
        Cdp direct; Cdp passthrough; String passthroughError; String directError;
    }

    interface Body { Outcome run(Ctx c) throws Exception; }

    static Outcome guard(Body b, Ctx c) {
        try { Outcome o = b.run(c); return o == null ? new Outcome(St.ERROR, "no outcome") : o; }
        catch (Throwable t) { return classify(t); }
    }

    static void navigate(Ctx c, String path) throws Exception {
        c.bidi.send("browsingContext.navigate", m("context", c.context, "url", c.base + path, "wait", "complete"));
    }

    /** script.evaluate in the probe tab, primitive result unwrapped; awaits promises. */
    static Object eval(Ctx c, String expr) throws Exception {
        Map<String, Object> r = c.bidi.send("script.evaluate", m("expression", expr, "target", m("context", c.context), "awaitPromise", true, "resultOwnership", "none"));
        if ("exception".equals(r.get("type"))) throw new ProtoError("javascript error", String.valueOf(at(r, "exceptionDetails.text")));
        return at(r, "result.value");
    }

    static void subscribe(Ctx c, String... events) throws Exception { c.bidi.send("session.subscribe", m("events", List.of(events))); }

    static byte[] b64(String s) { return s == null ? new byte[0] : Base64.getDecoder().decode(s); }
    static boolean isPng(byte[] b) { return b.length > 8 && (b[0] & 0xff) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G'; }
    static boolean isJpeg(byte[] b) { return b.length > 3 && (b[0] & 0xff) == 0xff && (b[1] & 0xff) == 0xd8; }
    static boolean isPdf(byte[] b) { return b.length > 4 && b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F'; }

    static Map<String, Body> bidiBodies() {
        Map<String, Body> b = new LinkedHashMap<>();
        b.put("NETWORK", c -> {
            subscribe(c, "network.beforeRequestSent", "network.responseCompleted");
            c.bidi.events.clear();
            navigate(c, "/?network");
            Map<String, Object> e = c.bidi.waitEvent(ev -> "network.responseCompleted".equals(ev.get("method"))
                    && String.valueOf(at(ev, "params.request.url")).contains("/?network"), 8000);
            if (e != null) return Outcome.yes("responseCompleted status " + at(e, "params.response.status"));
            return c.bidi.waitEvent(ev -> "network.beforeRequestSent".equals(ev.get("method")), 500) != null
                    ? Outcome.partial("beforeRequestSent only") : new Outcome(St.NO, "no network events");
        });
        b.put("CONSOLE", c -> {
            subscribe(c, "log.entryAdded");
            eval(c, "console.log('" + MARK + "-console'); 1");
            Map<String, Object> e = c.bidi.waitEvent(ev -> "log.entryAdded".equals(ev.get("method"))
                    && String.valueOf(at(ev, "params.text")).contains(MARK + "-console"), 5000);
            return e != null ? Outcome.yes("log.entryAdded level " + at(e, "params.level")) : new Outcome(St.NO, "no log.entryAdded");
        });
        b.put("DOM_SNAPSHOT", c -> {
            String html = String.valueOf(eval(c, "document.documentElement.outerHTML"));
            return html.contains("gatf-probe-page") ? Outcome.yes(html.length() + " chars") : new Outcome(St.ERROR, "marker missing");
        });
        b.put("SCREENSHOT", c -> {
            byte[] png = b64(str(c.bidi.send("browsingContext.captureScreenshot", m("context", c.context)), "data"));
            return isPng(png) ? Outcome.yes(png.length + " byte PNG") : new Outcome(St.ERROR, "not a PNG");
        });
        b.put("RESPONSE_BODY", c -> {
            String coll = str(c.bidi.send("network.addDataCollector", m("dataTypes", List.of("response"), "maxEncodedDataSize", 10_000_000)), "collector");
            try {
                subscribe(c, "network.responseCompleted");
                eval(c, "fetch('/body.json').then(r=>r.text())");
                Map<String, Object> e = c.bidi.waitEvent(ev -> "network.responseCompleted".equals(ev.get("method"))
                        && String.valueOf(at(ev, "params.request.url")).endsWith("/body.json"), 8000);
                if (e == null) return new Outcome(St.ERROR, "no responseCompleted for /body.json");
                Map<String, Object> d = c.bidi.send("network.getData", m("dataType", "response", "request", str(e, "params.request.request"), "collector", coll, "disown", true));
                String v = str(d, "bytes.value");
                if ("base64".equals(str(d, "bytes.type"))) v = new String(b64(v), StandardCharsets.UTF_8);
                return v != null && v.contains(MARK) ? Outcome.yes("getData " + str(d, "bytes.type")) : new Outcome(St.ERROR, "body without marker");
            } finally { try { c.bidi.send("network.removeDataCollector", m("collector", coll)); } catch (Exception ignored) { } }
        });
        b.put("SCREENCAST", c -> {
            String file = null; Outcome start;
            try {
                Map<String, Object> r = c.bidi.send("browsingContext.startScreencast", m("context", c.context));
                String sc = str(r, "screencast");
                eval(c, "document.body.style.background='rgb(200,10,10)'; 1");
                Thread.sleep(1500);
                Map<String, Object> s = c.bidi.send("browsingContext.stopScreencast", m("screencast", sc));
                file = String.valueOf(s.keySet());
                start = Outcome.partial("startScreencast writes a file (stop result keys " + file + "); no pushed frames");
            } catch (Exception e) { start = classify(e); }
            String poll;
            try {
                byte[] jpg = b64(str(c.bidi.send("browsingContext.captureScreenshot", m("context", c.context, "format", m("type", "image/jpeg", "quality", 0.6))), "data"));
                poll = isJpeg(jpg) ? "polled JPEG captureScreenshot ok" : "polled captureScreenshot not JPEG";
            } catch (Exception e) { poll = "polled JPEG failed: " + classify(e).note(); }
            if (start.st() == St.PARTIAL) return new Outcome(St.PARTIAL, start.note() + "; " + poll);
            return poll.startsWith("polled JPEG captureScreenshot ok") ? Outcome.partial("startScreencast " + start.st().label + " (" + start.note() + "); " + poll)
                    : new Outcome(St.NO, "startScreencast " + start.note() + "; " + poll);
        });
        b.put("METRICS", c -> {
            String j = String.valueOf(eval(c, "JSON.stringify({heap:(performance.memory?performance.memory.usedJSHeapSize:null),nodes:document.getElementsByTagName('*').length})"));
            Object heap = at(Json.parse(j), "heap");
            return heap != null ? Outcome.yes("page JS; heap " + heap) : Outcome.partial("page JS; no performance.memory (no heap metrics)");
        });
        b.put("CPU_PROFILE", c -> new Outcome(St.NONE, "no WebDriver BiDi command; see goog:cdp column"));
        b.put("COVERAGE", c -> new Outcome(St.NONE, "no WebDriver BiDi command; see goog:cdp column"));
        b.put("PRINT_PDF", c -> {
            byte[] pdf = b64(str(c.bidi.send("browsingContext.print", m("context", c.context)), "data"));
            return isPdf(pdf) ? Outcome.yes(pdf.length + " byte PDF") : new Outcome(St.ERROR, "not a PDF");
        });
        b.put("ROUTE", c -> routeProbe(c, true));
        b.put("ROUTE_RESPONSE_STAGE", c -> {
            subscribe(c, "network.responseStarted");
            String coll = null;
            try { coll = str(c.bidi.send("network.addDataCollector", m("dataTypes", List.of("response"), "maxEncodedDataSize", 1_000_000)), "collector"); } catch (Exception ignored) { }
            String icpt = str(c.bidi.send("network.addIntercept", m("phases", List.of("responseStarted"),
                    "urlPatterns", List.of(m("type", "string", "pattern", c.base + "/stage.json")))), "intercept");
            String[] bodyNote = { "getData not tried" };
            final String fcoll = coll;
            Consumer<Map<String, Object>> hook = ev -> {
                if (!"network.responseStarted".equals(ev.get("method")) || !Boolean.TRUE.equals(at(ev, "params.isBlocked"))) return;
                String req = str(ev, "params.request.request");
                if (fcoll != null) {
                    c.bidi.sendAsync("network.getData", m("dataType", "response", "request", req, "collector", fcoll)).orTimeout(3, TimeUnit.SECONDS)
                        .handle((r, t) -> {
                            bodyNote[0] = t != null ? "getData while paused: timeout" : r.get("error") != null
                                    ? "getData while paused: " + r.get("error") : "getData while paused: ok";
                            c.bidi.sendAsync("network.continueResponse", m("request", req));
                            return null;
                        });
                } else c.bidi.sendAsync("network.continueResponse", m("request", req));
            };
            c.bidi.hooks.add(hook);
            try {
                Object v = eval(c, "fetch('/stage.json').then(r=>r.text())");
                boolean ok = String.valueOf(v).contains(MARK);
                if (!ok) return new Outcome(St.ERROR, "fetch result " + short1(String.valueOf(v)));
                return bodyNote[0].endsWith("ok") ? Outcome.yes("continueResponse ok; " + bodyNote[0])
                        : Outcome.partial("continueResponse ok; " + bodyNote[0] + " (body needs the request to complete)");
            } finally {
                c.bidi.hooks.remove(hook);
                try { c.bidi.send("network.removeIntercept", m("intercept", icpt)); } catch (Exception ignored) { }
                if (coll != null) try { c.bidi.send("network.removeDataCollector", m("collector", coll)); } catch (Exception ignored) { }
            }
        });
        b.put("DOM_SNAPSHOT_RICH", c -> {
            Map<String, Object> r = c.bidi.send("script.evaluate", m("expression", "document.getElementById('host')", "target", m("context", c.context),
                    "awaitPromise", false, "resultOwnership", "none", "serializationOptions", m("maxDomDepth", 4, "includeShadowTree", "all")));
            String ser = Json.write(r);
            Object styled = eval(c, "getComputedStyle(document.getElementById('gatf-probe-page')).color");
            boolean shadow = ser.contains("gatf-probe-closed-shadow");
            String n = "computed style " + styled + "; closed shadow root " + (shadow ? "serialized" : "NOT serialized");
            return shadow && "rgb(1, 2, 3)".equals(styled) ? Outcome.yes(n) : Outcome.partial(n);
        });
        b.put("PAGE_VITALS", c -> {
            subscribe(c, "script.message");
            String id = str(c.bidi.send("script.addPreloadScript", m("functionDeclaration",
                    "(ch) => { addEventListener('load', () => ch('" + MARK + "-preload:' + location.search)); }",
                    "arguments", List.of(m("type", "channel", "value", m("channel", MARK))))), "script");
            try {
                navigate(c, "/?preload");
                Map<String, Object> e = c.bidi.waitEvent(ev -> "script.message".equals(ev.get("method"))
                        && MARK.equals(at(ev, "params.channel")) && String.valueOf(at(ev, "params.data.value")).contains("?preload"), 6000);
                return e != null ? Outcome.yes("preload script + channel message on new document") : new Outcome(St.ERROR, "no script.message");
            } finally { try { c.bidi.send("script.removePreloadScript", m("script", id)); } catch (Exception ignored) { } }
        });
        b.put("USER_CONTEXTS", c -> {
            String uc = str(c.bidi.send("browser.createUserContext", m()), "userContext");
            try {
                String tab = str(c.bidi.send("browsingContext.create", m("type", "tab", "userContext", uc)), "context");
                c.bidi.send("browsingContext.navigate", m("context", tab, "url", c.base + "/?uc", "wait", "complete"));
                c.bidi.send("browsingContext.close", m("context", tab));
                return Outcome.yes("createUserContext + tab + navigate + close");
            } finally { try { c.bidi.send("browser.removeUserContext", m("userContext", uc)); } catch (Exception ignored) { } }
        });
        b.put("INSECURE_CERTS", c -> {
            String uc = str(c.bidi.send("browser.createUserContext", m("acceptInsecureCerts", true)), "userContext");
            try { c.bidi.send("browser.removeUserContext", m("userContext", uc)); } catch (Exception ignored) { }
            return new Outcome(St.ACCEPTED, "parameter accepted; effect not measured (no TLS site in the probe)");
        });
        b.put("EMU_VIEWPORT", c -> {
            c.bidi.send("browsingContext.setViewport", m("context", c.context, "viewport", m("width", 412, "height", 915), "devicePixelRatio", 2.625));
            try {
                String v = String.valueOf(eval(c, "innerWidth + ',' + devicePixelRatio"));
                return "412,2.625".equals(v) ? Outcome.yes(v) : Outcome.partial("innerWidth,dpr = " + v);
            } finally { c.bidi.send("browsingContext.setViewport", m("context", c.context, "viewport", null, "devicePixelRatio", null)); }
        });
        b.put("EMU_USER_AGENT", c -> {
            c.bidi.send("emulation.setUserAgentOverride", m("userAgent", MARK + "-UA", "contexts", List.of(c.context)));
            try {
                String v = String.valueOf(eval(c, "navigator.userAgent"));
                return v.equals(MARK + "-UA") ? Outcome.yes("navigator.userAgent overridden") : Outcome.partial("navigator.userAgent = " + short1(v));
            } finally { c.bidi.send("emulation.setUserAgentOverride", m("userAgent", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_GEOLOCATION", c -> {
            String perm;
            try { c.bidi.send("permissions.setPermission", m("descriptor", m("name", "geolocation"), "state", "granted", "origin", c.base)); perm = "granted"; }
            catch (Exception e) { perm = "setPermission " + classify(e).st().label; }
            c.bidi.send("emulation.setGeolocationOverride", m("coordinates", m("latitude", 12.97, "longitude", 77.59), "contexts", List.of(c.context)));
            try {
                Object v = eval(c, "new Promise(r=>navigator.geolocation.getCurrentPosition(p=>r(String(p.coords.latitude)),e=>r('error '+e.code),{timeout:4000}))");
                return "12.97".equals(String.valueOf(v)) ? Outcome.yes("latitude 12.97; permission " + perm) : Outcome.partial("result " + v + "; permission " + perm);
            } finally { c.bidi.send("emulation.setGeolocationOverride", m("coordinates", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_LOCALE", c -> {
            c.bidi.send("emulation.setLocaleOverride", m("locale", "de-DE", "contexts", List.of(c.context)));
            try {
                String v = String.valueOf(eval(c, "Intl.DateTimeFormat().resolvedOptions().locale"));
                return v.startsWith("de") ? Outcome.yes("Intl locale " + v) : Outcome.partial("Intl locale " + v);
            } finally { c.bidi.send("emulation.setLocaleOverride", m("locale", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_TIMEZONE", c -> {
            c.bidi.send("emulation.setTimezoneOverride", m("timezone", "Asia/Kolkata", "contexts", List.of(c.context)));
            try {
                String v = String.valueOf(eval(c, "Intl.DateTimeFormat().resolvedOptions().timeZone"));
                return "Asia/Kolkata".equals(v) || "Asia/Calcutta".equals(v) ? Outcome.yes("timeZone " + v) : Outcome.partial("timeZone " + v);
            } finally { c.bidi.send("emulation.setTimezoneOverride", m("timezone", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_TOUCH", c -> {
            c.bidi.send("emulation.setTouchOverride", m("maxTouchPoints", 5, "contexts", List.of(c.context)));
            try {
                String v = String.valueOf(eval(c, "String(navigator.maxTouchPoints)"));
                return "5".equals(v) ? Outcome.yes("maxTouchPoints 5") : Outcome.partial("maxTouchPoints " + v);
            } finally { c.bidi.send("emulation.setTouchOverride", m("maxTouchPoints", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_OFFLINE", c -> {
            c.bidi.send("emulation.setNetworkConditions", m("networkConditions", m("type", "offline"), "contexts", List.of(c.context)));
            try {
                String v = String.valueOf(eval(c, "fetch('/offline.json').then(()=>'online',()=>'offline')"));
                return "offline".equals(v) ? Outcome.yes("fetch fails while offline") : Outcome.partial("fetch " + v);
            } finally { c.bidi.send("emulation.setNetworkConditions", m("networkConditions", null, "contexts", List.of(c.context))); }
        });
        b.put("EMU_PERMISSIONS", c -> {
            String q = "navigator.permissions.query({name:'notifications'}).then(s=>s.state)";
            String before = String.valueOf(eval(c, q));
            c.bidi.send("permissions.setPermission", m("descriptor", m("name", "notifications"), "state", "denied", "origin", c.base));
            String denied = String.valueOf(eval(c, q));
            c.bidi.send("permissions.setPermission", m("descriptor", m("name", "notifications"), "state", "granted", "origin", c.base));
            String granted = String.valueOf(eval(c, q));
            c.bidi.send("permissions.setPermission", m("descriptor", m("name", "notifications"), "state", "prompt", "origin", c.base));
            String reset = String.valueOf(eval(c, q));
            String n = "before " + before + ", denied " + denied + ", granted " + granted + ", reset " + reset;
            return "denied".equals(denied) && "granted".equals(granted) && "prompt".equals(reset) ? Outcome.yes(n) : Outcome.partial(n);
        });
        b.put("CACHE_DISABLE", c -> {
            c.bidi.send("network.setCacheBehavior", m("cacheBehavior", "bypass", "contexts", List.of(c.context)));
            c.bidi.send("network.setCacheBehavior", m("cacheBehavior", "default", "contexts", List.of(c.context)));
            return new Outcome(St.ACCEPTED, "bypass + default accepted; cache effect not measured (the site sends no-store)");
        });
        b.put("TAB_EVENTS", c -> {
            subscribe(c, "browsingContext.contextCreated", "browsingContext.contextDestroyed");
            String tab = str(c.bidi.send("browsingContext.create", m("type", "tab")), "context");
            Map<String, Object> cr = c.bidi.waitEvent(ev -> "browsingContext.contextCreated".equals(ev.get("method")) && tab.equals(at(ev, "params.context")), 5000);
            c.bidi.send("browsingContext.close", m("context", tab));
            Map<String, Object> de = c.bidi.waitEvent(ev -> "browsingContext.contextDestroyed".equals(ev.get("method")) && tab.equals(at(ev, "params.context")), 5000);
            c.bidi.send("browsingContext.activate", m("context", c.context));
            return cr != null && de != null ? Outcome.yes("contextCreated + contextDestroyed for a new tab")
                    : Outcome.partial("created event " + (cr != null) + ", destroyed event " + (de != null));
        });
        b.put("COOKIES", c -> {
            Map<String, Object> part = m("type", "context", "context", c.context);
            c.bidi.send("storage.setCookie", m("cookie", m("name", "gatfprobe", "value", m("type", "string", "value", "1"),
                    "domain", URI.create(c.base).getHost(), "path", "/"), "partition", part));
            Object got = at(c.bidi.send("storage.getCookies", m("filter", m("name", "gatfprobe"), "partition", part)), "cookies");
            String doc = String.valueOf(eval(c, "document.cookie"));
            c.bidi.send("storage.deleteCookies", m("filter", m("name", "gatfprobe"), "partition", part));
            String after = String.valueOf(eval(c, "document.cookie"));
            boolean ok = got instanceof List<?> l && l.size() == 1 && doc.contains("gatfprobe=1") && !after.contains("gatfprobe");
            return ok ? Outcome.yes("set/get/delete round trip") : Outcome.partial("get " + got + "; document.cookie " + short1(doc) + " / after delete " + short1(after));
        });
        b.put("FILE_UPLOAD", c -> {
            Path f = c.tmp.resolve(MARK + "-upload.txt");
            Files.writeString(f, "probe");
            Object nodes = at(c.bidi.send("browsingContext.locateNodes", m("context", c.context, "locator", m("type", "css", "value", "#file"))), "nodes");
            String shared = str(nodes, "0.sharedId");
            c.bidi.send("input.setFiles", m("context", c.context, "element", m("sharedId", shared), "files", List.of(f.toAbsolutePath().toString())));
            String v = String.valueOf(eval(c, "document.getElementById('file').files.length ? document.getElementById('file').files[0].name : ''"));
            return v.equals(f.getFileName().toString()) ? Outcome.yes("input.setFiles " + v) : Outcome.partial("files[0] = '" + v + "'");
        });
        return b;
    }

    /** M4 + H3: an intercept scoped to the probe tab answers a fetch with a synthetic body. */
    static Outcome routeProbe(Ctx c, boolean scoped) throws Exception {
        subscribe(c, "network.beforeRequestSent");
        Map<String, Object> p = m("phases", List.of("beforeRequestSent"), "urlPatterns", List.of(m("type", "string", "pattern", c.base + "/routed.json")));
        if (scoped) p.put("contexts", List.of(c.context));
        String icpt;
        try { icpt = str(c.bidi.send("network.addIntercept", p), "intercept"); }
        catch (ProtoError e) {
            if (!scoped) throw e;
            Outcome o = routeProbe(c, false);
            return o.st() == St.YES ? Outcome.partial("unscoped intercept only (contexts rejected: " + short1(e.getMessage()) + ")") : o;
        }
        Consumer<Map<String, Object>> hook = ev -> {
            if (!"network.beforeRequestSent".equals(ev.get("method")) || !Boolean.TRUE.equals(at(ev, "params.isBlocked"))) return;
            if (!String.valueOf(at(ev, "params.request.url")).endsWith("/routed.json")) return;
            c.bidi.sendAsync("network.provideResponse", m("request", str(ev, "params.request.request"), "statusCode", 200, "reasonPhrase", "OK",
                    "headers", List.of(m("name", "content-type", "value", m("type", "string", "value", "application/json"))),
                    "body", m("type", "string", "value", "{\"routed\":\"" + MARK + "\"}")));
        };
        c.bidi.hooks.add(hook);
        try {
            String v = String.valueOf(eval(c, "fetch('/routed.json').then(r=>r.text())"));
            if (!v.contains("\"routed\"")) return new Outcome(St.ERROR, "fetch saw " + short1(v));
            if (!scoped) return Outcome.yes("unscoped intercept fulfilled the request");
            // the same fetch from another tab must reach the real server
            String other = str(c.bidi.send("browsingContext.create", m("type", "tab", "background", true)), "context");
            try {
                c.bidi.send("browsingContext.navigate", m("context", other, "url", c.base + "/?other", "wait", "complete"));
                Map<String, Object> r = c.bidi.send("script.evaluate", m("expression", "fetch('/routed.json').then(r=>r.text())",
                        "target", m("context", other), "awaitPromise", true, "resultOwnership", "none"));
                String w = String.valueOf(at(r, "result.value"));
                return w.contains(MARK) && !w.contains("\"routed\"") ? Outcome.yes("context-scoped intercept fulfilled the request; another tab was not intercepted")
                        : Outcome.partial("intercepted in its tab, but the other tab saw " + short1(w));
            } finally { try { c.bidi.send("browsingContext.close", m("context", other)); c.bidi.send("browsingContext.activate", m("context", c.context)); } catch (Exception ignored) { } }
        } finally {
            c.bidi.hooks.remove(hook);
            try { c.bidi.send("network.removeIntercept", m("intercept", icpt)); } catch (Exception ignored) { }
        }
    }

    /** The CDP-only rows, run against a CDP sink (direct page socket or goog:cdp passthrough). */
    static Map<String, Body> cdpBodies(boolean passthrough) {
        Map<String, Body> b = new LinkedHashMap<>();
        b.put("CPU_PROFILE", c -> {
            Cdp d = passthrough ? c.passthrough : c.direct;
            d.send("Profiler.enable", m()); d.send("Profiler.start", m());
            eval(c, "gatfWork(200000)");
            Object nodes = at(d.send("Profiler.stop", m()), "profile.nodes");
            return nodes instanceof List<?> l && !l.isEmpty() ? Outcome.yes(l.size() + " profile nodes") : new Outcome(St.ERROR, "empty profile");
        });
        b.put("COVERAGE", c -> {
            Cdp d = passthrough ? c.passthrough : c.direct;
            d.send("Profiler.enable", m());
            d.send("Profiler.startPreciseCoverage", m("callCount", true, "detailed", true));
            d.send("DOM.enable", m()); d.send("CSS.enable", m()); d.send("CSS.startRuleUsageTracking", m());
            eval(c, "gatfWork(1000)");
            Object js = at(d.send("Profiler.takePreciseCoverage", m()), "result");
            Object css = at(d.send("CSS.stopRuleUsageTracking", m()), "ruleUsage");
            d.send("Profiler.stopPreciseCoverage", m());
            boolean ok = js instanceof List<?> jl && !jl.isEmpty() && css instanceof List<?>;
            return ok ? Outcome.yes("js scripts " + ((List<?>) js).size() + ", css rules " + ((List<?>) css).size()) : new Outcome(St.ERROR, "empty coverage");
        });
        b.put("SCREENCAST", c -> {
            Cdp d = passthrough ? c.passthrough : c.direct;
            d.subscribe("Page.screencastFrame");
            d.send("Page.enable", m());
            d.send("Page.startScreencast", m("format", "jpeg", "quality", 50, "everyNthFrame", 1));
            eval(c, "document.body.style.background='rgb(10,200,10)'; 1");
            Map<String, Object> e = d.waitEvent("Page.screencastFrame", 5000);
            try { d.send("Page.stopScreencast", m()); } catch (Exception ignored) { }
            return e != null ? Outcome.yes("pushed screencastFrame event") : new Outcome(St.ERROR, "no screencastFrame in 5 s");
        });
        b.put("DOM_SNAPSHOT_RICH", c -> {
            Cdp d = passthrough ? c.passthrough : c.direct;
            Map<String, Object> s = d.send("DOMSnapshot.captureSnapshot", m("computedStyles", List.of("color")));
            boolean shadow = Json.write(at(s, "strings")).contains("gatf-probe-closed-shadow");
            return shadow ? Outcome.yes("closed shadow root in snapshot") : Outcome.partial("snapshot without closed shadow content");
        });
        b.put("METRICS", c -> {
            Cdp d = passthrough ? c.passthrough : c.direct;
            d.send("Performance.enable", m());
            Object ms = at(d.send("Performance.getMetrics", m()), "metrics");
            return ms instanceof List<?> l && Json.write(l).contains("JSHeapUsedSize") ? Outcome.yes(l.size() + " metrics") : new Outcome(St.ERROR, "no JSHeapUsedSize");
        });
        return b;
    }

    /** Classic-WebDriver fallbacks BiDiTransport already uses (and the only path on a browser without BiDi). */
    static Map<String, Body> classicBodies() {
        Map<String, Body> b = new LinkedHashMap<>();
        b.put("DOM_SNAPSHOT", c -> {
            String h = String.valueOf(c.classic.s("POST", "/execute/sync", m("script", "return document.documentElement.outerHTML", "args", List.of())));
            return h.contains("gatf-probe-page") ? Outcome.yes("executeScript") : new Outcome(St.ERROR, "marker missing");
        });
        b.put("SCREENSHOT", c -> isPng(b64(String.valueOf(c.classic.s("GET", "/screenshot", null)))) ? Outcome.yes("GET screenshot") : new Outcome(St.ERROR, "not PNG"));
        b.put("PRINT_PDF", c -> isPdf(b64(String.valueOf(c.classic.s("POST", "/print", m())))) ? Outcome.yes("POST print") : new Outcome(St.ERROR, "not PDF"));
        b.put("METRICS", c -> {
            Object v = c.classic.s("POST", "/execute/sync", m("script", "return performance.memory ? 'heap' : 'noheap'", "args", List.of()));
            return "heap".equals(v) ? Outcome.yes("executeScript; heap") : Outcome.partial("executeScript; no performance.memory");
        });
        b.put("DOM_SNAPSHOT_RICH", c -> {
            Object v = c.classic.s("POST", "/execute/sync", m("script", "return getComputedStyle(document.getElementById('gatf-probe-page')).color", "args", List.of()));
            Object sh = c.classic.s("POST", "/execute/sync", m("script", "var h=document.getElementById('host');"
                    + "return String(h.shadowRoot===null) + ',' + String(document.documentElement.outerHTML.indexOf('gatf-probe-'+'closed-shadow')<0)", "args", List.of()));
            if (!"rgb(1, 2, 3)".equals(v)) return new Outcome(St.ERROR, "style " + v);
            return "true,true".equals(sh) ? Outcome.partial("executeScript styles; closed shadow root unreachable from page script")
                    : Outcome.yes("executeScript styles; closed shadow content visible (" + sh + ")");
        });
        return b;
    }

    // ------------------------------------------------------------------ probe command

    static final class Opts {
        String browser = "chrome", driverUrl, driverBin, browserBin, out = "bidi-probe-results";
        boolean headless; List<String> driverArgs = new ArrayList<>(), browserArgs = new ArrayList<>();
        String repo = ".";
    }

    static Opts parse(String[] a, int from) {
        Opts o = new Opts();
        for (int k = from; k < a.length; k++) {
            String v = k + 1 < a.length ? a[k + 1] : null;
            switch (a[k]) {
                case "--browser": o.browser = v.toLowerCase(Locale.ROOT); k++; break;
                case "--driver-url": o.driverUrl = v; k++; break;
                case "--driver-bin": o.driverBin = v; k++; break;
                case "--driver-arg": o.driverArgs.add(v); k++; break;
                case "--browser-bin": o.browserBin = v; k++; break;
                case "--browser-arg": o.browserArgs.add(v); k++; break;
                case "--out": o.out = v; k++; break;
                case "--repo": o.repo = v; k++; break;
                case "--headless": o.headless = true; break;
                default: throw new IllegalArgumentException("unknown option " + a[k]);
            }
        }
        if (!Set.of("chrome", "edge", "firefox", "safari").contains(o.browser)) throw new IllegalArgumentException("--browser must be chrome, edge, firefox or safari");
        return o;
    }

    static Map<String, Object> capabilities(Opts o, boolean bidi) {
        Map<String, Object> c = m();
        List<String> args = new ArrayList<>(o.browserArgs);
        switch (o.browser) {
            case "chrome", "edge" -> {
                c.put("browserName", o.browser.equals("edge") ? "MicrosoftEdge" : "chrome");
                if (o.headless) args.add("--headless=new");
                Map<String, Object> opt = m("args", args);
                if (o.browserBin != null) opt.put("binary", o.browserBin);
                c.put(o.browser.equals("edge") ? "ms:edgeOptions" : "goog:chromeOptions", opt);
            }
            case "firefox" -> {
                c.put("browserName", "firefox");
                if (o.headless) args.add("-headless");
                Map<String, Object> opt = m("args", args);
                if (o.browserBin != null) opt.put("binary", o.browserBin);
                c.put("moz:firefoxOptions", opt);
            }
            default -> c.put("browserName", "safari");
        }
        if (bidi) c.put("webSocketUrl", true);
        return c;
    }

    static int freePort() throws IOException { try (ServerSocket s = new ServerSocket(0)) { return s.getLocalPort(); } }

    static Process startDriver(Opts o, int port) throws IOException {
        String bin = o.driverBin != null ? o.driverBin : switch (o.browser) {
            case "chrome" -> "chromedriver"; case "edge" -> "msedgedriver"; case "firefox" -> "geckodriver"; default -> "safaridriver"; };
        List<String> cmd = new ArrayList<>(List.of(bin));
        if (o.browser.equals("chrome") || o.browser.equals("edge")) cmd.add("--port=" + port);
        else { cmd.add("--port"); cmd.add(String.valueOf(port)); }
        cmd.addAll(o.driverArgs);
        return new ProcessBuilder(cmd).redirectErrorStream(true).redirectOutput(ProcessBuilder.Redirect.DISCARD).start();
    }

    static Map<String, Object> probe(Opts o) throws Exception {
        Process[] drv = { null };
        HttpServer[] srv = { null };
        Ctx c = new Ctx();
        Thread hook = new Thread(() -> cleanup(c, srv[0], drv[0]));
        Runtime.getRuntime().addShutdownHook(hook);   // Ctrl-C mid-run still ends the session and the driver
        Map<String, Object> res = m("tool", "tools/bidi-probe v" + VERSION, "date", Instant.now().toString(), "browser", o.browser);
        String bidiError = null;
        try {
            String url = o.driverUrl;
            if (url == null) {
                int port = freePort();
                drv[0] = startDriver(o, port);
                url = "http://127.0.0.1:" + port;
                Classic st = new Classic(url);
                long end = System.currentTimeMillis() + 20_000;
                while (true) {
                    try { if (Boolean.TRUE.equals(at(st.call("GET", "/status", null), "ready"))) break; } catch (Exception ignored) { }
                    if (System.currentTimeMillis() > end) throw new IllegalStateException("driver did not become ready at " + url);
                    if (!drv[0].isAlive()) throw new IllegalStateException("driver exited with " + drv[0].exitValue());
                    Thread.sleep(200);
                }
            }
            srv[0] = site();
            c.base = "http://127.0.0.1:" + srv[0].getAddress().getPort();
            c.tmp = Files.createTempDirectory(MARK);
            c.classic = new Classic(url);
            try { c.classic.newSession(capabilities(o, true)); }
            catch (ProtoError e) { bidiError = "webSocketUrl session refused: " + short1(e.getMessage()); c.classic.newSession(capabilities(o, false)); }
            Map<String, Object> caps = c.classic.caps;
            res.put("browserName", caps.get("browserName"));
            res.put("browserVersion", caps.get("browserVersion"));
            res.put("platformName", caps.get("platformName"));
            res.put("driverVersion", firstNonNull(str(caps, "chrome.chromedriverVersion"), str(caps, "msedge.msedgedriverVersion"),
                    str(caps, "moz:geckodriverVersion")));
            Object ws = caps.get("webSocketUrl");
            if (bidiError == null && !(ws instanceof String)) bidiError = "no webSocketUrl in the new-session capabilities (no BiDi)";
            res.put("bidiSession", bidiError == null);
            if (bidiError != null) res.put("bidiError", bidiError);

            if (bidiError == null) {
                c.bidi = Rpc.open("bidi", (String) ws);
                c.context = str(c.bidi.send("browsingContext.getTree", m("maxDepth", 0)), "contexts.0.context");
                navigate(c, "/");
                if (o.browser.equals("chrome") || o.browser.equals("edge")) {
                    try { c.passthrough = passthroughCdp(c.bidi, c.context); } catch (Exception e) { c.passthroughError = classify(e).note(); }
                    String dbg = firstNonNull(str(caps, "goog:chromeOptions.debuggerAddress"), str(caps, "ms:edgeOptions.debuggerAddress"));
                    if (dbg != null) {
                        try { c.cdpPage = Rpc.open("cdp", pageSocket(dbg, c.base)); c.direct = directCdp(c.cdpPage); } catch (Exception e) { c.directError = classify(e).note(); }
                    } else c.directError = "no debuggerAddress capability";
                }
            } else c.classic.s("POST", "/url", m("url", c.base + "/"));

            Map<String, Body> bb = bidiBodies(), cb = cdpBodies(false), pb = cdpBodies(true), kb = classicBodies();
            List<Object> rows = new ArrayList<>();
            for (Probe p : CATALOGUE) {
                Map<String, Object> row = m("id", p.id(), "capability", p.capability(), "cdpToday", p.cdpToday(), "bidiPlan", p.bidiPlan());
                if (c.bidi == null) row.put("bidi", new Outcome(St.NA, bidiError).json());
                else {
                    if (!p.id().equals("NETWORK") && !p.id().startsWith("ROUTE") && !p.id().equals("PAGE_VITALS")) safeNavigate(c);
                    row.put("bidi", guard(bb.get(p.id()), c).json());
                }
                if (pb.containsKey(p.id()) && c.bidi != null && (o.browser.equals("chrome") || o.browser.equals("edge"))) {
                    safeNavigate(c);
                    row.put("googCdp", c.passthrough == null ? new Outcome(St.NO, c.passthroughError).json() : guard(pb.get(p.id()), c).json());
                    safeNavigate(c);
                    row.put("cdp", c.direct == null ? new Outcome(St.NA, c.directError).json() : guard(cb.get(p.id()), c).json());
                }
                if (kb.containsKey(p.id())) {
                    if (c.bidi != null) safeNavigate(c); else c.classic.s("POST", "/url", m("url", c.base + "/"));
                    row.put("classic", guard(kb.get(p.id()), c).json());
                }
                rows.add(row);
                System.err.println(String.format("%-22s %s", p.id(), Json.write(row.get("bidi"))));
            }
            res.put("rows", rows);
        } finally {
            cleanup(c, srv[0], drv[0]);
            try { Runtime.getRuntime().removeShutdownHook(hook); } catch (IllegalStateException shuttingDown) { }
        }
        return res;
    }

    /** Idempotent: sockets, session, site, driver (and its children), temp files. */
    static synchronized void cleanup(Ctx c, HttpServer srv, Process drv) {
        if (c.cleaned) return;
        c.cleaned = true;
        if (c.cdpPage != null) c.cdpPage.close();
        if (c.bidi != null) c.bidi.close();
        if (c.classic != null) c.classic.quit();
        if (srv != null) srv.stop(0);
        if (drv != null) {
            drv.descendants().forEach(ProcessHandle::destroy);
            drv.destroy();
            try { if (!drv.waitFor(5, TimeUnit.SECONDS)) drv.destroyForcibly(); } catch (InterruptedException ignored) { drv.destroyForcibly(); }
        }
        if (c.tmp != null) {
            try (var w = Files.walk(c.tmp)) { w.sorted(java.util.Comparator.reverseOrder()).forEach(f -> f.toFile().delete()); } catch (IOException ignored) { }
        }
    }

    static void safeNavigate(Ctx c) { try { navigate(c, "/"); } catch (Exception ignored) { } }

    @SafeVarargs static <T> T firstNonNull(T... v) { for (T x : v) if (x != null) return x; return null; }

    /** The page target's WebSocket on a Chromium debugger address (the tab showing the probe site). */
    static String pageSocket(String debuggerAddress, String base) throws Exception {
        HttpResponse<String> r = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://" + debuggerAddress + "/json/list")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        for (Object t : (List<?>) Json.parse(r.body())) {
            if ("page".equals(at(t, "type")) && String.valueOf(at(t, "url")).startsWith(base)) return str(t, "webSocketDebuggerUrl");
        }
        throw new ProtoError("unknown error", "no page target showing " + base);
    }

    // ------------------------------------------------------------------ table

    static final List<String> COLS = List.of("bidi", "googCdp", "cdp", "classic");

    static String cell(Object o) {
        Outcome x = Outcome.from(o);
        if (x == null) return "";
        String n = x.note() == null || x.note().isBlank() ? "" : ": " + x.note().replace("|", "/");
        return "**" + x.st().label + "**" + n;
    }

    /** One Markdown table: a row per probe, a column per run (BiDi), plus per-run goog:cdp / CDP / classic where measured. */
    @SuppressWarnings("unchecked")
    static String table(List<Map<String, Object>> runs) {
        StringBuilder b = new StringBuilder();
        List<String> heads = new ArrayList<>();
        for (Map<String, Object> r : runs) {
            String who = r.get("browserName") + " " + r.get("browserVersion");
            for (String col : COLS) {
                boolean any = false;
                for (Object row : (List<Object>) r.getOrDefault("rows", List.of())) if (((Map<String, Object>) row).containsKey(col)) any = true;
                if (any) heads.add(who + " / " + (col.equals("bidi") ? "BiDi" : col.equals("googCdp") ? "goog:cdp" : col.equals("cdp") ? "CDP" : "classic"));
            }
        }
        b.append("| Probe | Capability | ").append(String.join(" | ", heads)).append(" |\n|---|---|");
        for (int k = 0; k < heads.size(); k++) b.append("---|");
        b.append('\n');
        Set<String> ids = new LinkedHashSet<>();
        for (Probe p : CATALOGUE) ids.add(p.id());
        for (Map<String, Object> r : runs) for (Object row : (List<Object>) r.getOrDefault("rows", List.of())) ids.add(String.valueOf(((Map<String, Object>) row).get("id")));
        for (String id : ids) {
            String cap = CATALOGUE.stream().filter(p -> p.id().equals(id)).map(Probe::capability).findFirst().orElse("?");
            b.append("| ").append(id).append(" | ").append(cap).append(" |");
            for (Map<String, Object> r : runs) {
                Map<String, Object> row = null;
                for (Object x : (List<Object>) r.getOrDefault("rows", List.of())) if (id.equals(((Map<String, Object>) x).get("id"))) row = (Map<String, Object>) x;
                for (String col : COLS) {
                    boolean any = false;
                    for (Object x : (List<Object>) r.getOrDefault("rows", List.of())) if (((Map<String, Object>) x).containsKey(col)) any = true;
                    if (any) b.append(' ').append(row == null ? "" : cell(row.get(col))).append(" |");
                }
            }
            b.append('\n');
        }
        for (Map<String, Object> r : runs) {
            b.append("\n- ").append(r.get("browserName")).append(' ').append(r.get("browserVersion")).append(" on ").append(r.get("platformName"))
             .append(", driver ").append(r.get("driverVersion")).append(", ").append(r.get("date"));
            if (r.get("bidiError") != null) b.append(", ").append(r.get("bidiError"));
        }
        return b.append('\n').toString();
    }

    /** Counts per status for one run's BiDi column (the D-3 summary line). */
    @SuppressWarnings("unchecked")
    static Map<String, Integer> summary(Map<String, Object> run) {
        Map<String, Integer> s = new TreeMap<>();
        for (Object row : (List<Object>) run.getOrDefault("rows", List.of())) {
            Outcome o = Outcome.from(((Map<String, Object>) row).get("bidi"));
            if (o != null) s.merge(o.st().label, 1, Integer::sum);
        }
        return s;
    }

    // ------------------------------------------------------------------ selftest (offline)

    static int checks = 0, failures = 0;
    static void check(boolean ok, String what) { checks++; if (!ok) { failures++; System.err.println("FAIL " + what); } }

    @SuppressWarnings("unchecked")
    static int selftest(Opts o) throws Exception {
        // 1. JSON round trip, including escapes and the separators JSON allows raw but JS does not.
        String tricky = "q\"b\\s/\n\t\u0001\u00e9\ud83d\ude00\u2028";
        Map<String, Object> doc = m("a", tricky, "n", List.of(1L, 2.5, -3L, true, false), "z", null, "o", m("k", m()), "e", List.of());
        Object back = Json.parse(Json.write(doc));
        check(doc.equals(back), "json round trip");
        check(Json.parse(Json.pretty(doc)).equals(doc), "pretty json round trip");
        check(!Json.write(m("x", "\u2028")).contains("\u2028"), "U+2028 escaped");
        check(Long.valueOf(42).equals(Json.parse("42")) && Double.valueOf(1e3).equals(Json.parse("1e3")), "json numbers");
        for (String bad : List.of("{", "[1,", "\"x", "{\"a\" 1}", "tru", "1 2", "", "01", "\"\\x\"", "\"a\u0001b\"", "\"\\u12\"", "1.", "-", "[".repeat(600) + "]".repeat(600))) {
            boolean threw = false; try { Json.parse(bad); } catch (IllegalArgumentException e) { threw = true; }
            check(threw, "json rejects " + bad);
        }
        check(new java.math.BigInteger("12345678901234567890").equals(Json.parse("12345678901234567890")), "big integers stay exact");
        check(Json.write(List.of(Double.NaN, Double.POSITIVE_INFINITY)).equals("[null,null]"), "NaN/Infinity written as null");
        check(Json.parse("[".repeat(400) + "]".repeat(400)) instanceof List, "deep but bounded nesting parses");
        check("v".equals(at(Json.parse("{\"a\":[{\"b\":\"v\"}]}"), "a.0.b")) && at(Json.parse("{\"a\":[]}"), "a.3") == null, "path lookup");

        // 2. Error classification: unknown / unsupported -> no; everything else -> error.
        check(classify(new ProtoError("unknown command", "browsingContext.startScreencast")).st() == St.NO, "unknown command is no");
        check(classify(new ProtoError("unsupported operation", "x")).st() == St.NO, "unsupported operation is no");
        check(classify(new ProtoError("-32601", "'Profiler.foo' wasn't found")).st() == St.NO, "CDP method not found is no");
        check(classify(new ProtoError("invalid argument", "contexts")).st() == St.ERROR, "invalid argument is error");
        check(classify(new ProtoError("invalid argument", "method not found in params")).st() == St.ERROR, "invalid argument stays error whatever the text");
        check(classify(new java.util.concurrent.TimeoutException()).st() == St.ERROR, "timeout is error");
        check(classify(new ProtoError("unknown error", "x".repeat(500))).note().length() <= 160, "notes are bounded");

        // 3. The catalogue covers every Capability constant, ids are unique, every BiDi row has a body.
        Path cap = Path.of(o.repo, "alldep-jar/src/main/java/com/gatf/selenium/trace/Capability.java");
        List<String> consts = capabilityConstants(cap);
        check(consts.size() >= 12, "Capability.java parsed (" + consts.size() + " constants)");
        Set<String> covered = new LinkedHashSet<>();
        for (Probe p : CATALOGUE) covered.add(p.capability());
        for (String k : consts) check(covered.contains(k), "Capability." + k + " has a probe row");
        for (Probe p : CATALOGUE) check(p.capability().equals("-") || consts.contains(p.capability()), p.id() + " names a real Capability");
        Set<String> ids = new LinkedHashSet<>();
        for (Probe p : CATALOGUE) check(ids.add(p.id()), "unique id " + p.id());
        Map<String, Body> bb = bidiBodies();
        for (Probe p : CATALOGUE) check(bb.containsKey(p.id()), "BiDi body for " + p.id());
        for (Probe p : CATALOGUE) if (p.cdpOnly()) check(cdpBodies(false).containsKey(p.id()), "CDP body for CDP-only " + p.id());
        check(bb.keySet().equals(ids), "no BiDi body without a catalogue row");

        // 4. Table rendering is deterministic and escapes cell separators.
        Map<String, Object> run = (Map<String, Object>) Json.parse(Json.write(m("browserName", "firefox", "browserVersion", "159.0", "platformName", "linux",
                "driverVersion", "0.37.0", "date", "2026-11-16T00:00:00Z", "rows", List.of(
                    m("id", "SCREENCAST", "bidi", new Outcome(St.PARTIAL, "file | only").json(), "classic", new Outcome(St.YES, "").json()),
                    m("id", "CPU_PROFILE", "bidi", new Outcome(St.NONE, "no command").json())))));
        String t = table(List.of(run));
        check(t.equals(table(List.of(run))), "table deterministic");
        check(t.contains("| SCREENCAST | SCREENCAST | **partial**: file / only | **yes** |"), "table row + pipe escape\n" + t);
        check(t.contains("firefox 159.0 / BiDi") && t.contains("firefox 159.0 / classic") && !t.contains("/ CDP"), "table columns only where measured");
        check(summary(run).equals(Map.of("none", 1, "partial", 1)), "summary counts");
        check(Outcome.from(new Outcome(St.ACCEPTED, "n").json()).equals(new Outcome(St.ACCEPTED, "n")), "outcome json round trip");

        // 5. Capabilities: BiDi asks for webSocketUrl, the fallback session does not; headless maps per browser.
        Opts f = parse(new String[] { "--browser", "firefox", "--headless" }, 0);
        check(Boolean.TRUE.equals(capabilities(f, true).get("webSocketUrl")) && !capabilities(f, false).containsKey("webSocketUrl"), "webSocketUrl only for BiDi");
        check(Json.write(capabilities(f, true)).contains("-headless"), "firefox headless arg");
        check(Json.write(capabilities(parse(new String[] { "--browser", "chrome", "--headless" }, 0), true)).contains("--headless=new"), "chrome headless arg");
        check("safari".equals(capabilities(parse(new String[] { "--browser", "safari" }, 0), true).get("browserName")), "safari caps");
        boolean threw = false; try { parse(new String[] { "--browser", "opera" }, 0); } catch (IllegalArgumentException e) { threw = true; }
        check(threw, "unknown browser rejected");

        // 6. The local test site serves the page and the JSON marker.
        HttpServer srv = site();
        try {
            String base = "http://127.0.0.1:" + srv.getAddress().getPort();
            HttpClient h = HttpClient.newHttpClient();
            String page = h.send(HttpRequest.newBuilder(URI.create(base + "/")).build(), HttpResponse.BodyHandlers.ofString()).body();
            String js = h.send(HttpRequest.newBuilder(URI.create(base + "/body.json")).build(), HttpResponse.BodyHandlers.ofString()).body();
            check(page.contains("gatf-probe-page") && page.contains("mode:'closed'"), "site page");
            check(MARK.equals(at(Json.parse(js), "marker")), "site json");
        } finally { srv.stop(0); }

        System.err.println(checks + " checks, " + failures + " failures");
        return failures == 0 ? 0 : 1;
    }

    // ------------------------------------------------------------------ main

    @SuppressWarnings("unchecked")
    public static void main(String[] a) throws Exception {
        String cmd = a.length == 0 ? "help" : a[0];
        switch (cmd) {
            case "probe" -> {
                Opts o = parse(a, 1);
                Map<String, Object> res = probe(o);
                Path dir = Path.of(o.out);
                Files.createDirectories(dir);
                String name = (res.get("browserName") + "-" + res.get("browserVersion")).replaceAll("[^A-Za-z0-9._-]", "_") + ".json";
                Files.writeString(dir.resolve(name), Json.pretty(res));
                System.out.print(table(List.of(res)));
                System.out.println("\nBiDi column: " + summary(res) + "\nwrote " + dir.resolve(name));
            }
            case "table" -> {
                List<Map<String, Object>> runs = new ArrayList<>();
                for (int k = 1; k < a.length; k++) runs.add((Map<String, Object>) Json.parse(Files.readString(Path.of(a[k]))));
                System.out.print(table(runs));
            }
            case "selftest" -> System.exit(selftest(parse(a, 1)));
            default -> {
                System.err.println("usage: java tools/bidi-probe/BidiProbe.java probe --browser chrome|edge|firefox|safari [--headless] [--driver-url URL | --driver-bin PATH]");
                System.err.println("         [--driver-arg ARG]... [--browser-bin PATH] [--browser-arg ARG]... [--out DIR]");
                System.err.println("       java tools/bidi-probe/BidiProbe.java table RESULT.json...");
                System.err.println("       java tools/bidi-probe/BidiProbe.java selftest [--repo DIR]");
                System.exit(cmd.equals("help") ? 0 : 2);
            }
        }
    }
}
