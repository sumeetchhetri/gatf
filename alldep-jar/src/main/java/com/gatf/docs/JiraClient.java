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
package com.gatf.docs;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Thin Jira search client for {@code gatf docs --requirements-jql}: {@code GATF_JIRA_URL} (base URL),
 * {@code GATF_JIRA_TOKEN} and optional {@code GATF_JIRA_USER} (Basic user:token; without it the token is sent as Bearer).
 * The token is never logged or put in error messages.
 *
 * <p>Δ190: {@code GATF_JIRA_API} = {@code cloud} ({@code /rest/api/3/search/jql}, token paging), {@code server}
 * (Data Center / Server: {@code /rest/api/2/search}, offset paging) or {@code auto} (default: cloud first, then server
 * when the cloud endpoint answers 404). A page token seen twice stops the paging (a known search/jql defect).
 */
public final class JiraClient {

    static final int PAGE = 100, MAX_PAGES = 500;

    private JiraClient() {}

    public static List<Traceability.Req> requirements(String jql, Map<String, String> env) throws IOException, InterruptedException {
        String base = env.get("GATF_JIRA_URL"), token = env.get("GATF_JIRA_TOKEN");
        if (base == null || base.isBlank() || token == null || token.isBlank()) {
            throw new IllegalArgumentException("--requirements-jql needs GATF_JIRA_URL and GATF_JIRA_TOKEN (optionally GATF_JIRA_USER)");
        }
        String auth = JiraRequirements.authorization(env.get("GATF_JIRA_USER"), token);
        String api = env.getOrDefault("GATF_JIRA_API", "auto").trim().toLowerCase(java.util.Locale.ROOT);
        if (!api.matches("auto|cloud|server")) throw new IllegalArgumentException("GATF_JIRA_API must be auto, cloud or server");
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(20)).followRedirects(HttpClient.Redirect.NEVER).build();   // never replay the token to a redirect target
        ObjectMapper om = new ObjectMapper();
        Fetch f = u -> send(http, u, auth);
        return search(base.trim(), jql, api, f, om);
    }

    /** One GET: status + body (a seam for tests). */
    interface Fetch {
        HttpResponse<String> get(java.net.URI u) throws IOException, InterruptedException;
    }

    private static HttpResponse<String> send(HttpClient http, java.net.URI u, String auth) throws IOException, InterruptedException {
        HttpRequest req = HttpRequest.newBuilder(u).timeout(Duration.ofSeconds(60)).header("Accept", "application/json").header("Authorization", auth).GET().build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }

    static List<Traceability.Req> search(String base, String jql, String api, Fetch f, ObjectMapper om) throws IOException, InterruptedException {
        List<Traceability.Req> out = new ArrayList<Traceability.Req>();
        if (!api.equals("server")) {
            java.util.Set<String> seen = new java.util.HashSet<String>();
            String tok = null;
            for (int p = 0; p < MAX_PAGES; p++) {
                HttpResponse<String> r = f.get(JiraRequirements.searchJqlUri(base, jql, tok, PAGE));
                if (p == 0 && r.statusCode() == 404 && api.equals("auto")) return searchServer(base, jql, f, om);   // Data Center / Server
                check(r);
                JsonNode page = om.readTree(r.body());
                out.addAll(JiraRequirements.map(page));
                tok = JiraRequirements.nextPageToken(page);
                if (tok == null || !seen.add(tok)) break;
            }
            return out;
        }
        return searchServer(base, jql, f, om);
    }

    private static List<Traceability.Req> searchServer(String base, String jql, Fetch f, ObjectMapper om) throws IOException, InterruptedException {
        List<Traceability.Req> out = new ArrayList<Traceability.Req>();
        int startAt = 0;
        for (int p = 0; p < MAX_PAGES && startAt >= 0; p++) {
            HttpResponse<String> r = f.get(JiraRequirements.searchUri(base, jql, startAt, PAGE));
            check(r);
            JsonNode page = om.readTree(r.body());
            out.addAll(JiraRequirements.map(page));
            startAt = JiraRequirements.nextStartAt(page);
        }
        return out;
    }

    private static void check(HttpResponse<String> r) throws IOException {
        if (r.statusCode() / 100 == 3) {
            throw new IOException("Jira search redirected (HTTP " + r.statusCode() + ") to " + r.headers().firstValue("Location").orElse("?")
                    + " — set GATF_JIRA_URL to the final base URL");
        }
        if (r.statusCode() == 410) {
            throw new IOException("Jira search failed: HTTP 410 (this Jira removed the legacy search API): set GATF_JIRA_API=cloud");
        }
        if (r.statusCode() != 200) {
            String b = r.body() == null ? "" : r.body().replaceAll("\\s+", " ");
            throw new IOException("Jira search failed: HTTP " + r.statusCode() + (b.isEmpty() ? "" : " " + b.substring(0, Math.min(200, b.length()))));
        }
    }
}
