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
package com.gatf.imports;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Q2 — Postman collection (v2.0 / v2.1, and the v1 format GATF's own generator exports) → {@link ApiRequest}s.
 *
 * <p>Carried over: folder structure (as "Folder / Request" names), method, URL incl. path variables, enabled headers
 * and query parameters, raw / urlencoded / form-data / GraphQL bodies, basic / bearer / API-key auth with folder and
 * collection inheritance, collection variables (returned for gatf-config {@code globalVariables}) and status-code
 * assertions from test scripts. {@code {{var}}} becomes GATF's {@code ${var}}. Everything else — other test
 * assertions, pre-request scripts, other auth types, dynamic variables — is listed in the unsupported report.
 *
 * <p>Δ189: every warning carries its JSON location ({@code item[1].item[0].request.auth}); body-field assertions and
 * variable captures in test scripts become expected nodes and workflow variables ({@link PostmanScripts}); OAuth 2.0
 * auth with a token becomes an Authorization header; an environment export can be merged ({@link #environment});
 * secret-looking variable values are not carried over ({@link ImportSecrets}).
 */
public class PostmanImporter {

    private static final ObjectMapper OM = new ObjectMapper();

    private ImportResult res;
    private final List<ApiRequest> out = new ArrayList<ApiRequest>();
    private int seq;
    // Δ189: the request being converted: its fidelity id and JSON location
    private int src;
    private String loc = "";

    public List<ApiRequest> read(String source, ImportResult res) throws Exception {
        this.res = res;
        JsonNode root = OM.readTree(source);
        if (root == null || !root.isObject()) throw new ImportException("not a Postman collection (expected a JSON object)");
        String base = "";
        if (root.has("collection") && root.get("collection").isObject()) { root = root.get("collection"); base = "collection."; }   // Postman API wrapper
        if (root.has("values") && "environment".equals(root.path("_postman_variable_scope").asText())) {
            throw new ImportException("this is a Postman environment, not a collection — import the collection and pass this file as its environment (--env)");
        }

        Map<String, Object> vars = new LinkedHashMap<String, Object>();
        int vi = -1;
        for (JsonNode v : arr(root.get("variable"))) {
            vi++;
            if (v.path("disabled").asBoolean(false) || text(v, "key") == null) continue;
            String value = v.path("value").isValueNode() ? v.path("value").asText() : v.path("value").toString();
            variable(vars, text(v, "key"), value, "secret".equals(v.path("type").asText()), base + "variable[" + vi + "]");
        }
        if (!vars.isEmpty()) res.variables = vars;
        renamedRefs(source);

        if (root.has("item")) {
            res.stat("format", "postman v2");
            scripts(root, "collection", base);
            walk(root.get("item"), "", root.get("auth"), base + "item");
        } else if (root.has("requests")) {
            res.stat("format", "postman v1");
            int i = 0;
            for (JsonNode r : arr(root.get("requests"))) { loc = base + "requests[" + i++ + "]"; v1(r); }
        } else {
            throw new ImportException("not a Postman collection (no 'item' or 'requests')");
        }
        res.stat("requests", out.size());
        return out;
    }

    /**
     * Δ189: merges a Postman environment export ({@code {"values": [{key, value, enabled, type}]}}) into
     * {@link ImportResult#variables}; an environment value overrides a collection variable of the same name.
     */
    public void environment(String source, ImportResult res) throws Exception {
        this.res = res;
        JsonNode root = OM.readTree(source);
        if (root == null || !root.isObject() || !root.path("values").isArray()) {
            throw new ImportException("not a Postman environment (expected a JSON object with 'values')");
        }
        Map<String, Object> vars = res.variables == null ? new LinkedHashMap<String, Object>() : res.variables;
        int i = -1, n = 0;
        for (JsonNode v : root.get("values")) {
            i++;
            if (!v.path("enabled").asBoolean(true) || text(v, "key") == null) continue;
            String value = v.path("value").isValueNode() ? v.path("value").asText() : v.path("value").toString();
            variable(vars, text(v, "key"), value, "secret".equals(v.path("type").asText()), "environment.values[" + i + "]");
            n++;
        }
        if (!vars.isEmpty()) res.variables = vars;
        res.stat("environment", (text(root, "name") == null ? "" : text(root, "name") + ": ") + n + " variable(s)");
    }

    /**
     * Δ189: one collection or environment variable: a name Velocity cannot read becomes a safe one (reported), and a
     * secret value (Postman {@code type: secret}, or a secret-looking name) is left empty (reported).
     */
    private void variable(Map<String, Object> vars, String key, String value, boolean secretType, String where) {
        String name = ImportSecrets.varName(key);
        if (!name.equals(key)) res.warn(where, "variable '" + key + "'", "renamed to '" + name + "': GATF variables are letters, digits and '_'");
        if ((secretType || ImportSecrets.isSecretName(key)) && value != null && !value.isEmpty() && !ImportSecrets.templated(value)) {
            res.warn(where, "variable '" + key + "'", "secret value not carried over: set " + name
                    + " from an environment variable or secret reference");
            value = "";
        }
        vars.put(name, value);
    }

    private static final Pattern REF = Pattern.compile("\\{\\{\\s*([A-Za-z_][A-Za-z0-9_.\\-]*)\\s*\\}\\}");

    /** Δ189: reports each {@code {{a.b}}} / {@code {{a-b}}} reference once, with the name it now has. */
    private void renamedRefs(String source) {
        java.util.Set<String> seen = new java.util.LinkedHashSet<String>();
        Matcher m = REF.matcher(source);
        while (m.find()) {
            String n = m.group(1);
            if (!ImportSecrets.varName(n).equals(n) && seen.add(n) && (res.variables == null || !res.variables.containsKey(ImportSecrets.varName(n)))) {
                res.warn("{{" + n + "}}", "variable reference '" + n + "'", "written as ${" + ImportSecrets.varName(n) + "}: GATF variables are letters, digits and '_'");
            }
        }
    }

    // ------------------------------------------------------------------ v2

    private void walk(JsonNode items, String prefix, JsonNode inheritedAuth, String path) {
        int idx = -1;
        for (JsonNode it : arr(items)) {
            idx++;
            String at = path + "[" + idx + "]";
            if (!it.isObject()) { res.warn(at, "item", "not a JSON object — skipped"); continue; }
            String name = text(it, "name");
            if (name == null) name = "Request " + (seq + 1);
            if (it.has("item")) {                                  // folder
                JsonNode auth = it.has("auth") && !it.get("auth").isNull() ? it.get("auth") : inheritedAuth;
                scripts(it, "folder '" + name + "'", at + ".");
                walk(it.get("item"), prefix + name + " / ", auth, at + ".item");
                continue;
            }
            seq++;
            src = res.source();
            loc = at;
            JsonNode req = it.get("request");
            if (req == null || req.isNull() || !(req.isObject() || req.isTextual())) {
                res.skipped(src, loc, prefix + name, "item without a request — skipped");
                continue;
            }
            ApiRequest r = new ApiRequest();
            r.line = seq;
            r.src = src;
            r.location = loc;
            r.name = prefix + name;
            if (req.isTextual()) {                                 // "request": "https://…" (GET)
                // Δ189: the shorthand still inherits folder / collection auth
                r.setFullUrl(ApiRequest.gatfVars(auth(inheritedAuth, r, req.asText())));
                out.add(r);
                continue;
            }
            r.description = description(req.get("description"));
            if (r.description == null) r.description = description(it.get("description"));
            r.method = req.path("method").asText("GET").toUpperCase(Locale.ROOT);

            String url = url(req.get("url"), r);
            headers(req.get("header"), r);
            JsonNode auth = req.has("auth") && !req.get("auth").isNull() ? req.get("auth") : inheritedAuth;
            url = auth(auth, r, url);
            if (ApiRequest.hasDynamicVar(url)) res.partial(src, loc + ".request.url", r.name + " url", "Postman dynamic variable — define it in GATF");
            r.setFullUrl(ApiRequest.gatfVars(url));
            body(req.get("body"), r);
            tests(it.get("event"), r, loc + ".event");
            if (it.has("protocolProfileBehavior") && it.get("protocolProfileBehavior").size() > 0) {
                res.partial(src, loc + ".protocolProfileBehavior", r.name + " settings " + it.get("protocolProfileBehavior").toString(),
                        "per-request client settings (redirects, TLS, body pruning) are not carried over — the executor's settings apply");
            }
            r.normalizeContentType("text/plain");
            out.add(r);
        }
    }

    private String url(JsonNode u, ApiRequest r) {
        if (u == null || u.isNull()) return "";
        if (u.isTextual()) return u.asText();
        String raw = text(u, "raw");
        if (raw == null) {
            StringBuilder b = new StringBuilder();
            String proto = text(u, "protocol");
            if (proto != null) b.append(proto).append("://");
            JsonNode host = u.get("host");
            b.append(host != null && host.isArray() ? join(host, ".") : (host == null ? "" : host.asText()));
            if (text(u, "port") != null) b.append(':').append(text(u, "port"));
            JsonNode path = u.get("path");
            String p = path != null && path.isArray() ? join(path, "/") : (path == null ? "" : path.asText());
            if (!p.isEmpty()) b.append(p.startsWith("/") ? "" : "/").append(p);
            List<String> q = new ArrayList<String>();
            for (JsonNode qp : arr(u.get("query"))) {
                if (qp.path("disabled").asBoolean(false) || text(qp, "key") == null) continue;
                q.add(text(qp, "key") + (qp.path("value").isNull() ? "" : "=" + qp.path("value").asText("")));
            }
            if (!q.isEmpty()) b.append('?').append(String.join("&", q));
            raw = b.toString();
        }   // else: Postman keeps raw in sync with the enabled query params
        for (JsonNode pv : arr(u.get("variable"))) {             // :id path variables
            String key = text(pv, "key");
            if (key == null) continue;
            String val = pv.path("value").asText("");
            String rep = val.isEmpty() ? "{{" + key + "}}" : val;
            raw = raw.replaceAll("(?<=/):" + Pattern.quote(key) + "(?=/|\\?|#|$)", Matcher.quoteReplacement(rep));
        }
        return raw;
    }

    private void headers(JsonNode h, ApiRequest r) {
        if (h == null || h.isNull()) return;
        if (h.isTextual()) {                                      // "K: V\nK2: V2"
            for (String line : h.asText().split("\\r?\\n")) {
                int c = line.indexOf(':');
                if (c > 0) r.putHeader(line.substring(0, c).trim(), ApiRequest.gatfVars(line.substring(c + 1).trim()));
            }
            return;
        }
        for (JsonNode e : arr(h)) {
            if (e.path("disabled").asBoolean(false) || text(e, "key") == null) continue;
            String v = e.path("value").asText("");
            if (ApiRequest.hasDynamicVar(v)) res.partial(src, loc + ".request.header", r.name + " header " + text(e, "key"), "Postman dynamic variable — define it in GATF");
            r.putHeader(text(e, "key"), ApiRequest.gatfVars(v));
        }
    }

    /** Applies auth; returns the (possibly query-extended) URL. */
    private String auth(JsonNode a, ApiRequest r, String url) {
        if (a == null || a.isNull()) return url;
        String type = a.path("type").asText("noauth");
        Map<String, String> p = authParams(a.get(type));
        switch (type) {
            case "noauth":
                return url;
            case "bearer":
                if (r.header("Authorization") == null) r.putHeader("Authorization", "Bearer " + ApiRequest.gatfVars(p.getOrDefault("token", "")));
                return url;
            case "basic": {
                String u = p.getOrDefault("username", ""), pw = p.getOrDefault("password", "");
                if (u.contains("{{") || pw.contains("{{")) {
                    res.partial(src, loc + " (auth)", r.name + " basic auth", "username/password use variables — add an Authorization: Basic header");
                } else if (r.header("Authorization") == null) {
                    r.putHeader("Authorization", "Basic " + Base64.getEncoder().encodeToString((u + ":" + pw).getBytes(StandardCharsets.UTF_8)));
                }
                return url;
            }
            case "apikey": {
                String key = p.getOrDefault("key", ""), val = ApiRequest.gatfVars(p.getOrDefault("value", ""));
                if (key.isEmpty()) return url;
                r.credentials.add(key.toLowerCase(Locale.ROOT));   // Δ189: an API key, whatever its name
                if ("query".equals(p.get("in"))) return url + (url.indexOf('?') >= 0 ? "&" : "?") + key + "=" + val;
                if (r.header(key) == null) r.putHeader(key, val);
                return url;
            }
            case "oauth2": {   // Δ189: the token (when the collection carries one) becomes a header or query parameter
                String token = p.getOrDefault("accessToken", "");
                String grant = p.getOrDefault("grant_type", p.getOrDefault("grantType", ""));
                if (token.isEmpty()) {
                    res.partial(src, loc + " (auth)", r.name + " oauth2 auth" + (grant.isEmpty() ? "" : " (" + grant + ")"),
                            "no access token in the collection — fetch one in a first test case and capture it as a workflow variable, "
                                    + "then send Authorization: Bearer ${token}");
                    return url;
                }
                String tok = ApiRequest.gatfVars(token);
                if ("queryParams".equals(p.get("addTokenTo"))) return url + (url.indexOf('?') >= 0 ? "&" : "?") + "access_token=" + tok;
                String prefix = p.getOrDefault("headerPrefix", "Bearer");
                if (r.header("Authorization") == null) r.putHeader("Authorization", (prefix.isEmpty() ? "" : prefix + " ") + tok);
                res.note(src, loc + " (auth)", r.name + " oauth2 auth", "the token is sent as is; GATF does not refresh it"
                        + (grant.isEmpty() ? "" : " (grant '" + grant + "')"));
                return url;
            }
            default:
                res.partial(src, loc + " (auth)", r.name + " auth", "'" + type + "' auth is not converted — set the header or GATF auth config");
                return url;
        }
    }

    /** v2.1: [{key,value}]; v2.0: {key: value}. */
    private static Map<String, String> authParams(JsonNode n) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (n == null) return m;
        if (n.isArray()) {
            for (JsonNode e : n) if (text(e, "key") != null) m.put(text(e, "key"), e.path("value").asText(""));
        } else if (n.isObject()) {
            n.fields().forEachRemaining(e -> m.put(e.getKey(), e.getValue().asText("")));
        }
        return m;
    }

    private void body(JsonNode b, ApiRequest r) {
        if (b == null || b.isNull() || b.path("disabled").asBoolean(false)) return;
        String mode = b.path("mode").asText("");
        switch (mode) {
            case "raw": {
                String raw = b.path("raw").asText("");
                if (raw.isEmpty()) return;
                r.body = ApiRequest.gatfVars(raw);
                if (ApiRequest.hasDynamicVar(raw)) res.partial(src, loc + ".request.body", r.name + " body", "Postman dynamic variable — define it in GATF");
                if (r.header("Content-Type") == null) {
                    String lang = b.path("options").path("raw").path("language").asText("text");
                    r.putHeader("Content-Type", rawType(lang));
                }
                return;
            }
            case "urlencoded": {
                List<String> kv = new ArrayList<String>();
                for (JsonNode e : arr(b.get("urlencoded"))) {
                    if (e.path("disabled").asBoolean(false) || text(e, "key") == null) continue;
                    kv.add(formEnc(text(e, "key")) + "=" + formEnc(e.path("value").asText("")));
                }
                if (kv.isEmpty()) return;
                r.body = String.join("&", kv);
                if (r.header("Content-Type") == null) r.putHeader("Content-Type", "application/x-www-form-urlencoded");
                return;
            }
            case "formdata":
                for (JsonNode e : arr(b.get("formdata"))) {
                    if (e.path("disabled").asBoolean(false) || text(e, "key") == null) continue;
                    String key = text(e, "key");
                    if ("file".equals(e.path("type").asText())) {
                        JsonNode src = e.get("src");
                        String path = src == null || src.isNull() ? "" : (src.isArray() ? (src.size() > 0 ? src.get(0).asText() : "") : src.asText());
                        if (path.isEmpty() || !ApiRequest.formPartExpressible(key, path)) {
                            res.partial(this.src, loc + ".request.body.formdata", r.name + " form file " + key, "no usable file path — add the part by hand");
                            continue;
                        }
                        r.formParts.add(key + ":file:" + path);
                    } else {
                        String v = ApiRequest.gatfVars(e.path("value").asText(""));
                        String ct = e.path("contentType").asText("text/plain");
                        if (v.isEmpty() || !ApiRequest.formPartExpressible(key, v)) {
                            res.partial(src, loc + ".request.body.formdata", r.name + " form field " + key, v.isEmpty() ? "empty text part — GATF skips it"
                                    : "GATF multipart parts cannot contain ':' — add this part by hand");
                            continue;
                        }
                        r.formParts.add(key + ":text:" + v + ":" + ct);
                    }
                }
                return;
            case "graphql": {   // Δ164: the graphql request type (query never templated, variables per value)
                JsonNode gv = b.path("graphql").path("variables");
                com.gatf.protocol.graphql.GraphQLImport.Mapped g = com.gatf.protocol.graphql.GraphQLImport.postman(
                        b.path("graphql").path("query").asText(""), gv.isMissingNode() || gv.isNull() ? "" : gv.isTextual() ? gv.asText() : gv.toString());
                r.graphql = g.spec;
                for (String note : g.notes) res.unsupported(seq, r.name + " graphql", note);
                if (!"POST".equals(r.upperMethod())) {
                    res.unsupported(seq, r.name + " graphql", "GraphQL over " + r.upperMethod() + " is imported as POST");
                    r.method = "POST";
                }
                return;
            }
            case "file":
                res.partial(src, loc + ".request.body", r.name + " body", "binary file body — set contentFile on the test case");
                return;
            case "":
            case "none":
                return;
            default:
                res.partial(src, loc + ".request.body", r.name + " body", "body mode '" + mode + "' is not converted");
        }
    }

    /** Encodes a urlencoded key/value, leaving {{var}} placeholders intact (as ${var}). */
    private static String formEnc(String s) {
        StringBuilder b = new StringBuilder();
        Matcher m = Pattern.compile("\\{\\{[^}]+\\}\\}").matcher(s);
        int last = 0;
        while (m.find()) {
            b.append(URLEncoder.encode(s.substring(last, m.start()), StandardCharsets.UTF_8));
            b.append(ApiRequest.gatfVars(m.group()));
            last = m.end();
        }
        b.append(URLEncoder.encode(s.substring(last), StandardCharsets.UTF_8));
        return b.toString();
    }

    private static String rawType(String lang) {
        switch (lang) {
            case "json": return "application/json";
            case "xml": return "application/xml";
            case "html": return "text/html";
            case "javascript": return "application/javascript";
            default: return "text/plain";
        }
    }

    // ------------------------------------------------------------------ scripts

    /**
     * Δ189: the item's test script → status code, expected nodes and workflow variables ({@link PostmanScripts});
     * pre-request scripts and untranslated test lines are reported with their location.
     */
    private void tests(JsonNode events, ApiRequest r, String where) {
        int k = -1;
        for (JsonNode ev : arr(events)) {
            k++;
            String src0 = script(ev);
            if (src0.isBlank()) continue;
            String listen = ev.path("listen").asText();
            String at = where + "[" + k + "].script";
            if (!"test".equals(listen)) {
                res.partial(src, at, r.name + " " + listen + " script", "scripts are not translated — use GATF hooks/plugins");
                continue;
            }
            PostmanScripts.Out o = PostmanScripts.tests(src0);
            if (o.status > 0) r.expectedStatus = o.status;
            r.expectedNodes.addAll(o.nodes);
            r.captures.putAll(o.captures);
            for (String[] u : o.untranslated) {
                res.partial(src, at + ".exec[" + u[0] + "]", r.name + " test script: " + trunc(u[1]), u[2]);
            }
        }
    }

    private void scripts(JsonNode container, String where, String path) {
        int k = -1;
        for (JsonNode ev : arr(container.get("event"))) {
            k++;
            if (!script(ev).isBlank()) {
                res.warn(path + "event[" + k + "]", where + " " + ev.path("listen").asText() + " script", "collection/folder scripts are not translated");
            }
        }
    }

    private static String trunc(String s) {
        return s.length() > 100 ? s.substring(0, 97) + "..." : s;
    }

    private static String script(JsonNode ev) {
        JsonNode exec = ev.path("script").path("exec");
        if (exec.isArray()) return join(exec, "\n");
        return exec.asText("");
    }

    // ------------------------------------------------------------------ v1 (incl. GATF's own export)

    private void v1(JsonNode q) {
        seq++;
        src = res.source();
        if (!q.isObject()) { res.skipped(src, loc, "request", "not a JSON object — skipped"); return; }
        ApiRequest r = new ApiRequest();
        r.line = seq;
        r.src = src;
        r.location = loc;
        r.name = text(q, "name") == null ? "Request " + seq : text(q, "name");
        r.description = description(q.get("description"));
        r.method = q.path("method").asText("GET").toUpperCase(Locale.ROOT);
        headers(q.get("headers"), r);
        r.setFullUrl(ApiRequest.gatfVars(q.path("url").asText("")));
        String mode = q.path("dataMode").asText("");
        JsonNode data = q.get("data");
        String raw = text(q, "rawModeData");
        if (raw == null && data != null && data.isTextual()) raw = data.asText();
        if ("raw".equals(mode) || (raw != null && !raw.isEmpty() && !"params".equals(mode) && !"urlencoded".equals(mode))) {
            if (raw != null && !raw.isEmpty()) r.body = ApiRequest.gatfVars(raw);
        } else if (data != null && data.isArray()) {
            List<String> kv = new ArrayList<String>();
            for (JsonNode e : data) {
                if (!e.path("enabled").asBoolean(true) || text(e, "key") == null) continue;
                String v = e.path("value").asText("");
                if ("params".equals(mode) && "file".equals(e.path("type").asText())) {
                    if (ApiRequest.formPartExpressible(text(e, "key"), v) && !v.isEmpty()) r.formParts.add(text(e, "key") + ":file:" + v);
                    else res.partial(src, loc + ".data", r.name + " form file " + text(e, "key"), "no usable file path — add the part by hand");
                } else if ("params".equals(mode)) {
                    if (!v.isEmpty() && ApiRequest.formPartExpressible(text(e, "key"), v)) r.formParts.add(text(e, "key") + ":text:" + ApiRequest.gatfVars(v) + ":text/plain");
                    else res.partial(src, loc + ".data", r.name + " form field " + text(e, "key"), "empty or contains ':' — add by hand");
                } else {
                    kv.add(formEnc(text(e, "key")) + "=" + formEnc(v));
                }
            }
            if (!kv.isEmpty()) {
                r.body = String.join("&", kv);
                if (r.header("Content-Type") == null) r.putHeader("Content-Type", "application/x-www-form-urlencoded");
            }
        }
        String tests = text(q, "tests");
        if (tests != null) {
            ObjectNode ev = OM.createObjectNode();
            ev.put("listen", "test");
            ev.putObject("script").put("exec", tests);
            tests(OM.createArrayNode().add(ev), r, loc + ".tests");
        }
        String pre = text(q, "preRequestScript");
        if (pre != null && !pre.isBlank()) res.partial(src, loc + ".preRequestScript", r.name + " prerequest script", "scripts are not translated — use GATF hooks/plugins");
        r.normalizeContentType("text/plain");
        out.add(r);
    }

    // ------------------------------------------------------------------ json helpers

    private static Iterable<JsonNode> arr(JsonNode n) {
        List<JsonNode> l = new ArrayList<JsonNode>();
        if (n != null && n.isArray()) n.forEach(l::add);
        return l;
    }

    private static String text(JsonNode n, String field) {
        if (n == null) return null;
        JsonNode v = n.get(field);
        return v == null || v.isNull() || !v.isValueNode() ? null : v.asText();
    }

    private static String join(JsonNode a, String sep) {
        List<String> parts = new ArrayList<String>();
        a.forEach(e -> parts.add(e.asText()));
        return String.join(sep, parts);
    }

    private static String description(JsonNode d) {
        if (d == null || d.isNull()) return null;
        String s = d.isObject() ? d.path("content").asText("") : d.asText("");
        return s.isBlank() ? null : s;
    }
}
