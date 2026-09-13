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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

/** Δ174 (R2): a fake HashiCorp Vault serving KV v2 reads and AppRole login on 127.0.0.1. */
final class FakeVault implements AutoCloseable {

    static final String ROOT_TOKEN = "hvs.ROOT-token-0123456789abcdef";
    static final String ROLE_ID = "role-id-0123456789abcdef";
    static final String SECRET_ID = "secret-id-0123456789abcdef";
    static final String APPROLE_TOKEN = "hvs.APPROLE-client-token-0123456789";
    static final String PASSWORD = "V4ult-Sourced-Passw0rd-7f3a9c2e";
    static final String API_KEY = "vault-api-key-6d1b8e0f4a2c9d7e";

    final HttpServer server;
    final List<String> requests = Collections.synchronizedList(new ArrayList<>());
    final Map<String, String> lastHeaders = new ConcurrentHashMap<>();
    private final ObjectMapper om = new ObjectMapper();

    FakeVault() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String addr() {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void handle(HttpExchange x) throws IOException {
        String path = x.getRequestURI().getPath();
        requests.add(x.getRequestMethod() + " " + path);
        x.getRequestHeaders().forEach((k, v) -> lastHeaders.put(k.toLowerCase(), v.get(0)));
        try {
            if (path.equals("/v1/auth/approle/login") && x.getRequestMethod().equals("POST")) {
                JsonNode b = om.readTree(x.getRequestBody().readAllBytes());
                if (ROLE_ID.equals(b.path("role_id").asText()) && SECRET_ID.equals(b.path("secret_id").asText())) {
                    reply(x, 200, "{\"auth\":{\"client_token\":\"" + APPROLE_TOKEN + "\",\"lease_duration\":3600}}");
                } else {
                    reply(x, 400, "{\"errors\":[\"invalid role or secret ID\"]}");
                }
                return;
            }
            String tok = x.getRequestHeaders().getFirst("X-Vault-Token");
            if (!ROOT_TOKEN.equals(tok) && !APPROLE_TOKEN.equals(tok)) {
                reply(x, 403, "{\"errors\":[\"permission denied\"]}");
                return;
            }
            if (path.equals("/v1/kv/data/apps/shop") && x.getRequestMethod().equals("GET")) {
                reply(x, 200, "{\"data\":{\"data\":{\"password\":\"" + PASSWORD + "\",\"apiKey\":\"" + API_KEY
                        + "\",\"port\":5432},\"metadata\":{\"version\":3}}}");
                return;
            }
            reply(x, 404, "{\"errors\":[]}");
        } catch (Exception e) {
            reply(x, 500, "{\"errors\":[\"boom\"]}");
        }
    }

    private static void reply(HttpExchange x, int status, String body) throws IOException {
        byte[] b = body.getBytes(StandardCharsets.UTF_8);
        x.getResponseHeaders().add("Content-Type", "application/json");
        x.sendResponseHeaders(status, b.length);
        x.getResponseBody().write(b);
        x.close();
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
