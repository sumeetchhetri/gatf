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
package com.gatf.secret;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ174: a minimal HashiCorp Vault KV v2 reader. Configuration comes only from the environment:
 * <ul>
 * <li>{@code VAULT_ADDR} (required), {@code VAULT_NAMESPACE} (optional, Enterprise);</li>
 * <li>auth: {@code VAULT_TOKEN}, or AppRole {@code VAULT_ROLE_ID} + {@code VAULT_SECRET_ID} (login path
 * {@code VAULT_APPROLE_PATH}, default {@code approle}). A token wins when both are set.</li>
 * </ul>
 * Every credential it reads or receives is registered with the {@link Redactor}. Error messages name the address, the
 * path and the HTTP status, never a value.
 */
public final class VaultClient {

    static final Duration TIMEOUT = Duration.ofSeconds(10);
    private static final ObjectMapper OM = new ObjectMapper();

    private final Function<String, String> env;
    private final HttpClient http;
    private final Map<String, JsonNode> cache = new ConcurrentHashMap<>();
    private volatile String token;

    public VaultClient(Function<String, String> env) {
        this.env = env;
        this.http = HttpClient.newBuilder().connectTimeout(TIMEOUT).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    /** The value of {@code ref} (a {@link SecretRef.Source#VAULT} ref). */
    public String read(SecretRef ref) {
        JsonNode data = cache.computeIfAbsent(ref.locator, k -> fetch(ref));
        JsonNode v = data.get(ref.key);
        if (v == null || v.isNull()) {
            throw new SecretException("Vault secret " + ref.locator + " has no field '" + ref.key + "' (" + ref + ")");
        }
        return v.isTextual() ? v.asText() : v.toString();
    }

    private String addr() {
        String a = env.apply("VAULT_ADDR");
        if (a == null || a.isBlank()) {
            throw new SecretException("VAULT_ADDR is not set; it is needed for Vault secret refs");
        }
        a = a.trim();
        while (a.endsWith("/")) a = a.substring(0, a.length() - 1);
        if (!a.startsWith("http://") && !a.startsWith("https://")) {
            throw new SecretException("VAULT_ADDR must start with http:// or https://");
        }
        int from = a.indexOf("://") + 3, slash = a.indexOf('/', from);
        String authority = slash < 0 ? a.substring(from) : a.substring(from, slash);
        int at = authority.lastIndexOf('@');
        if (at >= 0) Redactor.register(authority.substring(0, at));   // user info is a credential: never shown
        URI u;
        try {
            u = new URI(a + "/v1/");
        } catch (Exception e) {
            throw new SecretException("VAULT_ADDR is not a valid URL");   // never echo it: it may carry user info
        }
        if (u.getHost() == null) throw new SecretException("VAULT_ADDR is not a valid URL");
        return a;
    }

    /** {@code addr} for messages: user info (http://user:pass@host) dropped. */
    static String shown(String addr) {
        int s = addr.indexOf("://");
        int from = s < 0 ? 0 : s + 3;
        int slash = addr.indexOf('/', from);
        int at = (slash < 0 ? addr : addr.substring(0, slash)).lastIndexOf('@');
        if (at < from) return addr;
        return addr.substring(0, from) + addr.substring(at + 1);
    }

    private JsonNode fetch(SecretRef ref) {
        String a = addr();
        String url = a + "/v1/" + enc(ref.mount()) + "/data/" + encPath(ref.path());
        HttpResponse<String> r = send(HttpRequest.newBuilder(uri(url)).GET(), a, true);
        if (r.statusCode() == 404) {
            throw new SecretException("Vault secret " + ref.locator + " not found at " + shown(a) + " (KV v2 mount '" + ref.mount() + "')");
        }
        if (r.statusCode() == 403) {
            throw new SecretException("Vault denied access to " + ref.locator + " at " + shown(a) + " (HTTP 403: check the token's policy)");
        }
        if (r.statusCode() != 200) {
            throw new SecretException("Vault returned HTTP " + r.statusCode() + " for " + ref.locator + " at " + shown(a));
        }
        JsonNode data;
        try {
            data = OM.readTree(r.body()).path("data").path("data");
        } catch (Exception e) {
            throw new SecretException("Vault reply for " + ref.locator + " is not KV v2 JSON");
        }
        if (!data.isObject()) throw new SecretException("Vault reply for " + ref.locator + " is not KV v2 JSON (no data.data)");
        // every field of a fetched secret is a secret: register them all, not only the one asked for
        data.fields().forEachRemaining(e -> { if (e.getValue().isTextual()) Redactor.register(e.getValue().asText()); });
        return data;
    }

    private String token(String a) {
        String t = token;
        if (t != null) return t;
        synchronized (this) {
            if (token != null) return token;
            String direct = env.apply("VAULT_TOKEN");
            if (direct != null && !direct.isBlank()) {
                Redactor.register(direct.trim());
                return token = direct.trim();
            }
            String role = env.apply("VAULT_ROLE_ID"), secret = env.apply("VAULT_SECRET_ID");
            if (role == null || role.isBlank() || secret == null || secret.isBlank()) {
                throw new SecretException("Vault auth is not configured: set VAULT_TOKEN, or VAULT_ROLE_ID and VAULT_SECRET_ID");
            }
            Redactor.register(role.trim());
            Redactor.register(secret.trim());
            String mount = env.apply("VAULT_APPROLE_PATH");
            mount = mount == null || mount.isBlank() ? "approle" : mount.trim();
            ObjectNode body = OM.createObjectNode().put("role_id", role.trim()).put("secret_id", secret.trim());
            HttpResponse<String> r = send(HttpRequest.newBuilder(uri(a + "/v1/auth/" + encPath(mount) + "/login"))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)), a, false);
            if (r.statusCode() != 200) {
                throw new SecretException("Vault AppRole login failed at " + shown(a) + " (HTTP " + r.statusCode() + ")");
            }
            String ct;
            try {
                ct = OM.readTree(r.body()).path("auth").path("client_token").asText(null);
            } catch (Exception e) {
                ct = null;
            }
            if (ct == null || ct.isBlank()) throw new SecretException("Vault AppRole login at " + shown(a) + " returned no client_token");
            Redactor.register(ct);
            return token = ct;
        }
    }

    private HttpResponse<String> send(HttpRequest.Builder b, String a, boolean auth) {
        b.timeout(TIMEOUT).header("Accept", "application/json");
        if (auth) b.header("X-Vault-Token", token(a));
        String ns = env.apply("VAULT_NAMESPACE");
        if (ns != null && !ns.isBlank()) b.header("X-Vault-Namespace", ns.trim());
        try {
            return http.send(b.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new SecretException("Interrupted while contacting Vault at " + shown(a));
        } catch (Exception e) {
            throw new SecretException("Vault is unreachable at " + shown(a) + " (" + e.getClass().getSimpleName() + ")");
        }
    }

    private static URI uri(String u) {
        try {
            return URI.create(u);
        } catch (IllegalArgumentException e) {
            throw new SecretException("VAULT_ADDR is not a valid URL");
        }
    }

    private static String enc(String seg) {
        return java.net.URLEncoder.encode(seg, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String encPath(String p) {
        StringBuilder b = new StringBuilder();
        for (String s : p.split("/")) {
            if (s.isEmpty()) continue;
            if (b.length() > 0) b.append('/');
            b.append(enc(s));
        }
        return b.toString();
    }
}
