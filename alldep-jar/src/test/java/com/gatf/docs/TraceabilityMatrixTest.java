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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import javax.net.ssl.SSLSession;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ190 — Jira-fixture requirements → matrix and coverage counts; reverse matrix; run matrix; result matching; Δ175 hook. */
class TraceabilityMatrixTest {

    @TempDir
    Path dir;

    private static String fixture(String name) throws Exception {
        return Files.readString(Paths.get(TraceabilityMatrixTest.class.getResource("/docs/" + name).toURI()));
    }

    private static HttpResponse<String> resp(int status, String body, URI uri) {
        return new HttpResponse<String>() {
            public int statusCode() { return status; }
            public HttpRequest request() { return null; }
            public Optional<HttpResponse<String>> previousResponse() { return Optional.empty(); }
            public HttpHeaders headers() { return HttpHeaders.of(Map.of(), (a, b) -> true); }
            public String body() { return body; }
            public Optional<SSLSession> sslSession() { return Optional.empty(); }
            public URI uri() { return uri; }
            public HttpClient.Version version() { return HttpClient.Version.HTTP_1_1; }
        };
    }

    @Test
    void jiraCloudPagesWithTokensAndServerFallback() throws Exception {
        List<URI> asked = new ArrayList<URI>();
        String p1 = fixture("jira/cloud-page1.json"), p2 = fixture("jira/cloud-page2.json"), dc = fixture("jira/server-page.json");
        List<Traceability.Req> cloud = JiraClient.search("https://x.atlassian.net/", "project = SHOP", "auto", u -> {
            asked.add(u);
            return resp(200, u.getQuery().contains("nextPageToken=page-2") ? p2 : p1, u);
        }, new ObjectMapper());
        assertThat(cloud).extracting(r -> r.id).containsExactly("SHOP-1", "SHOP-2", "SHOP-3", "SHOP-4");
        assertThat(cloud.get(0).module).isEqualTo("Payments");
        assertThat(cloud.get(1).module).isEqualTo("SHOP");
        assertThat(asked).hasSize(2);
        assertThat(asked.get(0).getPath()).isEqualTo("/rest/api/3/search/jql");

        // Data Center: search/jql is 404 → /rest/api/2/search with startAt paging
        List<URI> dcAsked = new ArrayList<URI>();
        List<Traceability.Req> server = JiraClient.search("https://jira.corp", "project = DC", "auto", u -> {
            dcAsked.add(u);
            return u.getPath().endsWith("/search/jql") ? resp(404, "", u) : resp(200, dc, u);
        }, new ObjectMapper());
        assertThat(server).extracting(r -> r.id).containsExactly("DC-7", "DC-8");
        assertThat(dcAsked.get(1).getPath()).isEqualTo("/rest/api/2/search");

        // a token that comes back again stops the paging (a known search/jql defect), no endless loop
        int[] calls = { 0 };
        JiraClient.search("https://x", "q", "cloud", u -> { calls[0]++; return resp(200, p1, u); }, new ObjectMapper());
        assertThat(calls[0]).isEqualTo(2);
        // the removed legacy API says what to do
        assertThatThrownBy(() -> JiraClient.search("https://x", "q", "server", u -> resp(410, "gone", u), new ObjectMapper()))
                .isInstanceOf(IOException.class).hasMessageContaining("GATF_JIRA_API=cloud");
    }

    private static TestDoc doc(String type, String source, String name, String reqs) {
        TestDoc d = new TestDoc();
        d.type = type;
        d.source = source;
        d.name = name;
        d.title = name == null ? source : name;
        d.module = TestDocsGenerator.module(source);
        d.addTags(reqs, TestDoc.DEFAULT_REQ);
        return d;
    }

    @Test
    void jiraMatrixCoverageAndReverseMatrixCounts() throws Exception {
        List<Traceability.Req> jira = new ArrayList<Traceability.Req>(JiraRequirements.map(new ObjectMapper().readTree(fixture("jira/cloud-page1.json"))));
        jira.addAll(JiraRequirements.map(new ObjectMapper().readTree(fixture("jira/cloud-page2.json"))));
        List<TestDoc> docs = new ArrayList<TestDoc>(List.of(doc("UI", "ui/pay.sel", "card", "@SHOP-1"), doc("UI", "ui/pay.sel", "card again", "@SHOP-1 @SHOP-2"),
                doc("API", "api/orders.xml", "refund", "@SHOP-2"), doc("API", "api/orders.xml", "history", ""), doc("UI", "ui/misc.sel", null, "@OTHER-9")));
        StableIds.assign(docs);
        Traceability.applyResults(docs, List.of(new Traceability.Result("ui/pay.sel", "[chrome] card", "passed", null),
                new Traceability.Result("ui/pay.sel", "[firefox] card", "failed", "boom"), new Traceability.Result("ui/pay.sel", "[chrome] card again", "passed", null),
                new Traceability.Result("orders.xml", "refund", "passed", null)));
        List<Traceability.Req> reqs = Traceability.requirements(jira, docs);
        List<String[]> m = Traceability.matrix(reqs, docs);
        assertThat(m).extracting(r -> r[0] + "=" + r[4] + "/" + r[8] + "/" + r[10]).containsExactly("SHOP-1=2/Failing/50.0%",
                "SHOP-2=2/Passing/100.0%", "SHOP-3=0/Not covered/", "SHOP-4=0/Not covered/", "OTHER-9=1/Not run/0.0%");
        assertThat(m.get(4)[9]).isEqualTo("not in requirements file");
        List<String[]> cov = Traceability.coverage(reqs, docs, m, true);
        assertThat(cov.get(1)[1]).isEqualTo("5");
        assertThat(cov.get(2)[1]).isEqualTo("3 (60.0%)");
        assertThat(cov.get(3)[1]).isEqualTo("2");
        assertThat(cov.get(4)[1]).isEqualTo("1 (20.0%)");
        assertThat(cov.stream().filter(r -> r[0].equals("Test cases with no requirement")).findFirst().get()[1]).isEqualTo("1");
        assertThat(Traceability.unlinked(docs)).extracting(r -> r[1]).containsExactly("history");

        // test × browser
        List<String[]> run = Traceability.runMatrix(docs);
        assertThat(run.get(0)).containsExactly("Test Case ID", "Title", "chrome", "firefox");
        assertThat(run.get(1)).endsWith("passed", "failed");
        assertThat(run.get(2)).endsWith("passed", "");

        // the same views as json / html
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir;
        JsonNode j = TraceView.json(TestDocsGenerator.model(docs, o));
        // model() without a requirements file: the tagged requirements only, all three covered
        assertThat(j.path("summary").path("coveragePct").asDouble()).isEqualTo(100.0);
        assertThat(j.path("unlinked")).hasSize(1);
        assertThat(j.path("testCases")).hasSize(5);
    }

    @Test
    void sameBaseNameInTwoFoldersDoesNotShareResults() {
        TestDoc a = doc("UI", "ui/a/login.sel", null, ""), b = doc("UI", "ui/b/login.sel", null, ""), c = doc("UI", "ui/c/solo.sel", null, "");
        List<TestDoc> ds = List.of(a, b, c);
        Traceability.applyResults(ds, List.of(new Traceability.Result("/abs/ui/a/login.sel", "[chrome]", "failed", "x"),
                new Traceability.Result("login.sel", "[chrome]", "passed", null), new Traceability.Result("other/solo.sel", "[chrome]", "passed", null)));
        assertThat(a.status).isEqualTo("failed");   // path match; the bare "login.sel" is ambiguous and ignored
        assertThat(b.status).isEqualTo("not run");
        assertThat(c.status).isEqualTo("passed");    // a unique base name still matches
    }

    @Test
    void matrixRowsHookExpandsCasesPerVariant() throws Exception {
        // Δ190a wires Δ175's data-matrix runs here; the hook and the result join work today
        List<TestDoc> docs = new ArrayList<TestDoc>(List.of(doc("UI", "ui/pay.sel", "card", "@SHOP-1"), doc("API", "api/x.xml", "plain", "")));
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir;
        o.matrix = d -> "UI".equals(d.type) ? List.of("staging/chrome/row 1", "staging/chrome/row 2") : null;
        Path results = dir.resolve("gatf-results.json");
        Files.writeString(results, "{\"tests\": [{\"suite\": \"ui/pay.sel\", \"name\": \"[chrome] card\", \"status\": \"passed\", \"profile\": \"staging\", \"row\": 1},"
                + "{\"suite\": \"ui/pay.sel\", \"name\": \"[chrome] card\", \"status\": \"failed\", \"error\": \"e\", \"profile\": \"staging\", \"row\": 2}]}");
        o.resultsFile = results;
        TestDocsGenerator.Model md = TestDocsGenerator.model(docs, o);
        assertThat(md.docs).extracting(d -> d.title + "=" + d.status).containsExactly("card [staging/chrome/row 1]=passed",
                "card [staging/chrome/row 2]=failed", "plain=not run");
        assertThat(md.docs.get(0).id).isNotEqualTo(md.docs.get(1).id);
        assertThat(md.runMatrix.get(0)).containsExactly("Test Case ID", "Title", "staging/chrome/row 1", "staging/chrome/row 2");
    }
}
