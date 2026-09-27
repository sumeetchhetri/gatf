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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Δ189: the sanitised fixture corpus (src/test/resources/imports/corpus): each file's fidelity numbers are pinned, every
 * warning has a location, the key mappings hold, and no credential from a fixture reaches any output.
 */
class ImportCorpusTest {

    static String res(String path) throws Exception {
        try (InputStream in = ImportCorpusTest.class.getResourceAsStream("/imports/" + path)) {
            if (in == null) throw new IllegalStateException("missing fixture " + path);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** Every importer and corpus file, with the expected {requests, converted, partial, skipped}. */
    static final Map<String, int[]> EXPECTED = new LinkedHashMap<String, int[]>();
    static {
        EXPECTED.put("postman|corpus/postman/shop-v21.postman_collection.json|corpus/postman/shop.postman_environment.json", new int[] { 10, 3, 5, 2 });
        EXPECTED.put("postman|corpus/postman/legacy-v20.postman_collection.json", new int[] { 2, 0, 2, 0 });
        EXPECTED.put("har|corpus/har/chrome-shop.har", new int[] { 7, 3, 4, 0 });
        EXPECTED.put("har|corpus/har/firefox-docs.har", new int[] { 5, 4, 1, 0 });
        EXPECTED.put("curl|corpus/curl/devtools.curl.txt", new int[] { 7, 2, 4, 1 });
        EXPECTED.put("curl|corpus/curl/devtools-cmd.curl.txt", new int[] { 1, 0, 1, 0 });
        EXPECTED.put("jmeter|corpus/jmeter/shop-load.jmx", new int[] { 8, 0, 5, 3 });
        EXPECTED.put("playwright|corpus/playwright/checkout.spec.ts", new int[] { 28, 20, 8, 0 });
        EXPECTED.put("playwright|corpus/playwright/imported-pages.spec.ts", new int[] { 12, 3, 9, 0 });
    }

    static ImportResult run(String key) throws Exception {
        String[] k = key.split("\\|");
        return Importers.importSource(k[0], res(k[1]), "corpus", null, null, k.length > 2 ? res(k[2]) : null);
    }

    /** Everything an import shows or writes: the file, the cases as XML, variables, stats and warnings. */
    static String allOutput(ImportResult r) throws Exception {
        StringBuilder b = new StringBuilder();
        if (r.content != null) b.append(r.content);
        if (r.testCases != null) b.append(WorkflowContextHandler.XOM.writeValueAsString(r.testCases));
        b.append(r.variables).append(r.stats).append(r.loadConfig).append(r.sideFiles);
        for (ImportResult.Unsupported u : r.unsupported) b.append(u.describe()).append('\n');
        b.append(WorkflowContextHandler.OM.writeValueAsString(r));   // the /import reply
        return b.toString();
    }

    @Test
    void corpusFidelityIsPinned() throws Exception {
        StringBuilder report = new StringBuilder();
        for (Map.Entry<String, int[]> e : EXPECTED.entrySet()) {
            ImportResult r = run(e.getKey());
            ImportResult.Fidelity f = r.fidelity;
            report.append(e.getKey()).append(" → ").append(f.summary()).append('\n');
            assertThat(new int[] { f.requests, f.converted, f.partial, f.skipped }).as(e.getKey() + ": " + f.summary()).containsExactly(e.getValue());
            assertThat(f.converted + f.partial + f.skipped).isEqualTo(f.requests);
            assertThat(r.stats.get("fidelity")).isEqualTo(f.summary());
            assertThat(f.warnings).isEqualTo(r.unsupported.size());
        }
        System.out.println(report);
    }

    @Test
    void everyWarningHasALocationExceptRunWideOnes() throws Exception {
        for (String key : EXPECTED.keySet()) {
            ImportResult r = run(key);
            for (ImportResult.Unsupported u : r.unsupported) {
                boolean runWide = u.construct.equals("-k / --insecure") || u.construct.endsWith("user-defined variable(s)");
                if (!runWide) assertThat(u.location).as(key + ": " + u.describe()).isNotBlank();
                assertThat(u.impact).isIn(ImportResult.Impact.INFO, ImportResult.Impact.PARTIAL, ImportResult.Impact.SKIPPED);
                assertThat(u.reason).isNotBlank();
            }
        }
    }

    private static final Pattern SECRET = Pattern.compile("corpus-[a-z0-9]+-[A-Z]{4}\\d{4}");

    @Test
    void noFixtureCredentialReachesAnyOutput() throws Exception {
        for (String key : EXPECTED.keySet()) {
            String[] k = key.split("\\|");
            if (k[0].equals("playwright")) continue;   // a typed password in a UI step is test data, not a credential header
            ImportResult r = run(key);
            String out = allOutput(r);
            Matcher m = SECRET.matcher(out);
            assertThat(m.find()).as(key + " leaked " + (m.find(0) ? m.group() : "")).isFalse();
            // and each fixture really had one, so the check is not vacuous
            String src = res(k[1]) + (k.length > 2 ? res(k[2]) : "");
            if (!k[1].contains("legacy")) assertThat(SECRET.matcher(src).find()).as(key + " has a credential to hide").isTrue();
        }
    }

    @Test
    void postmanMapsAssertionsCapturesAuthAndVariables() throws Exception {
        ImportResult r = run("postman|corpus/postman/shop-v21.postman_collection.json|corpus/postman/shop.postman_environment.json");
        Map<String, TestCase> m = ApiImportersTest.byName(r);
        TestCase login = m.get("Auth / Login");
        assertThat(login.getUrl()).isEqualTo("/${api_version}/login");          // {{api.version}} → a Velocity-safe name
        assertThat(login.getExpectedResCode()).isEqualTo(200);
        assertThat(login.getExpectedNodes()).containsExactly("$.user.name,==,Ada", "$.roles,contains,buyer", "$.token");
        assertThat(login.getWorkflowContextParameterMap()).containsEntry("accessToken", "$.token")
                .containsEntry("session", "#responseHeader[X-Session]");
        assertThat(login.getContent()).isEqualTo("{\"user\":\"ada\",\"password\":\"${password}\"}");
        assertThat(m.get("Catalog / List products").getHeaders()).containsEntry("Authorization", "Bearer ${accessToken}");
        assertThat(m.get("Catalog / List products").getExpectedNodes()).containsExactly("$.items[0].sku,regex,(?:^SKU-).*");
        assertThat(m.get("Catalog / Get product").getUrl()).isEqualTo("/products/SKU-1");
        assertThat(m.get("Catalog / Partner feed").getHeaders()).containsEntry("X-Partner-Key", "${X_Partner_Key}");
        assertThat(m.get("Orders / Refund (OAuth)").getHeaders()).containsEntry("Authorization", "Bearer ${refundToken}");
        assertThat(m).doesNotContainKey("Orders / Probe");
        // environment overrides the collection; secrets are empty; disabled values are left out
        assertThat(r.variables).containsEntry("baseUrl", "https://staging.shop.example.test").containsEntry("refundToken", "")
                .containsEntry("accessToken", "").containsEntry("region", "ap-south").doesNotContainKeys("old", "unused", "api.version");
        assertThat(r.unsupported).anyMatch(u -> java.util.Objects.equals(u.location, "item[0].item[0].event[0].script.exec[9]") && u.construct.contains("responseTime"));
    }

    @Test
    void postmanLegacyV20() throws Exception {
        ImportResult r = run("postman|corpus/postman/legacy-v20.postman_collection.json");
        Map<String, TestCase> m = ApiImportersTest.byName(r);
        assertThat(m.get("Ping").getUrl()).isEqualTo("/ping");
        assertThat(m.get("Search").getExpectedResCode()).isEqualTo(200);
        assertThat(m.get("Search").getExpectedNodes()).containsExactly("$.total,==,3");
        assertThat(m.get("Search").getDescription()).isEqualTo("Full-text search");
        assertThat(r.unsupported).allMatch(u -> u.construct.contains("basic auth"));   // {{user}}/{{pass}} cannot be base64'd ahead
    }

    @Test
    void postmanEnvironmentAloneIsRejectedWithAHint() {
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> Importers.importSource("postman", res("corpus/postman/shop.postman_environment.json"), "e", null))
                .isInstanceOf(ImportException.class).hasMessageContaining("--env");
    }

    @Test
    void harChromeAndFirefox() throws Exception {
        ImportResult c = run("har|corpus/har/chrome-shop.har");
        assertThat(c.stats).containsEntry("creator", "WebInspector 537.36");
        Map<String, TestCase> m = ApiImportersTest.byName(c);
        assertThat(m.get("GET /v1/me").getHeaders()).containsEntry("authorization", "Bearer ${bearerToken}")
                .doesNotContainKeys("sec-fetch-mode", "accept-encoding");
        assertThat(m.get("PUT /v1/notes/7").getContent()).isEqualTo("buy milk");             // base64 text body decoded
        assertThat(m.get("POST /v1/blob").getContent()).isNull();                            // binary: reported, not mangled
        assertThat(m.get("GET /v1/items").getExpectedResCode()).isEqualTo(200);              // 304 → 200
        assertThat(c.unsupported).anyMatch(u -> "entries[8].request.postData".equals(u.location));
        ImportResult f = run("har|corpus/har/firefox-docs.har");
        assertThat(f.stats).containsEntry("creator", "Firefox 128.0");
        Map<String, TestCase> fm = ApiImportersTest.byName(f);
        assertThat(fm.get("POST /api/search").getContent()).isEqualTo("q=rate+limits&lang=en");
        assertThat(fm.get("POST /api/login").getContent()).isEqualTo("user=ada&password=${password}");
        assertThat(fm.get("GET /").getHeaders()).doesNotContainKeys("Host", "Connection");
    }

    @Test
    void curlCorpus() throws Exception {
        ImportResult r = run("curl|corpus/curl/devtools.curl.txt");
        List<TestCase> c = r.testCases;
        assertThat(c.get(0).getUrl()).isEqualTo("/v1/orders?status=open");
        assertThat(c.get(1).getContentFile()).isEqualTo("payloads/import.json");
        assertThat(c.get(2).getMultipartContent()).containsExactly("doc:file:reports/q3.pdf:application/pdf", "title:text:Q3 report:text/plain");
        assertThat(c.get(4).getUrl()).isEqualTo("/v1/search?q=caf%C3%A9%20%26%20tea&limit=5");
        assertThat(r.unsupported).anyMatch(u -> java.util.Objects.equals(u.location, "line 20") && u.construct.startsWith("git log"));
        ImportResult w = run("curl|corpus/curl/devtools-cmd.curl.txt");
        assertThat(w.testCases.get(0).getContent()).isEqualTo("{\"a\":1}");
        assertThat(w.testCases.get(0).getHeaders()).containsEntry("x-api-key", "${x_api_key}");
    }

    @Test
    void jmeterScopeAssertionsExtractorsAndVariables() throws Exception {
        ImportResult r = run("jmeter|corpus/jmeter/shop-load.jmx");
        Map<String, TestCase> m = ApiImportersTest.byName(r);
        TestCase login = m.get("Login");
        assertThat(login.getBaseUrl()).isEqualTo("https://${host}");
        assertThat(login.getExpectedResCode()).isEqualTo(200);
        assertThat(login.getWorkflowContextParameterMap()).containsEntry("token", "$.token").containsEntry("userId", "$.user.id")
                .containsEntry("session", "#responseHeader[X-Session]");
        assertThat(login.getExpectedNodes()).isEmpty();                                     // the body-text assertion is not a node
        assertThat(m.get("Search").getUrl()).isEqualTo("/api/search?q=red+shoes");
        assertThat(m.get("Search").getExpectedNodes()).containsExactly("$.total,==,12");
        assertThat(m.get("Search").getWorkflowContextParameterMap()).doesNotContainKey("firstId");   // a body regex is reported
        assertThat(m.get("Add to cart").getHeaders()).containsEntry("Content-Type", "application/x-www-form-urlencoded");
        assertThat(m.get("Upload avatar").getMultipartContent()).containsExactly("avatar:file:avatar.png:image/png");
        assertThat(m.get("Reindex").getBaseUrl()).isEqualTo("https://admin.example.test");
        assertThat(m).doesNotContainKeys("Old checkout", "Check options", "Compute discount");
        assertThat(r.variables).containsEntry("host", "shop.example.test").containsEntry("admin_password", "");
        assertThat(r.loadConfig).containsEntry("concurrentUserSimulationNum", 20);
        @SuppressWarnings("unchecked")
        List<Map<String, String>> csv = (List<Map<String, String>>) r.stats.get("csvDataSets");
        assertThat(csv).hasSize(1);
        assertThat(csv.get(0)).containsEntry("filename", "data/users.csv").containsEntry("variableNames", "user,pass");
        assertThat(r.unsupported).anyMatch(u -> java.util.Objects.equals(u.location, "Shop plan › Buyers › Browse › Search › [RegexExtractor] first id"));
        // nothing in the plan is silently dropped: every element tag that is not converted appears in a warning or a stat
        for (String tag : List.of("AuthManager", "CSVDataSet", "IfController", "JSR223Sampler", "JSR223PostProcessor", "ConstantTimer", "ThreadGroup] Admins")) {
            assertThat(r.unsupported).as(tag).anyMatch(u -> (u.location + u.construct).contains(tag));
        }
        assertThat(r.stats).containsEntry("listenersIgnored", 1);
    }

    @Test
    void playwrightPageObjectsAndFixtures() throws Exception {
        ImportResult r = run("playwright|corpus/playwright/checkout.spec.ts");
        String c = r.content;
        assertThat(c).contains("beforeEach\n{\n  goto ${baseUrl}/\n}")
                .contains("subtest \"checkout / buyer signs in\"\n{\n  goto ${baseUrl}/login\n")       // fixture setup: lp.open()
                .contains("  type \"ada@example.test\" label@'~Email address'\n")                      // page-object method, const argument
                .contains("  click role@button[name='~Sign in']\n")
                .contains("  ?? role@heading[name='~My account'][level=1] visible =\"true\"\n")
                .contains("  ?? text@\"=Welcome back, Ada\" visible =\"true\"\n")
                .contains("  chord \\uE007 placeholder@'~Search products'\n")                           // press('Enter')
                .contains("  click css@'[data-sku=\"SKU-7\"] button.add'\n")                           // template with a parameter
                .contains("  ?? testid@cart-count text =\"2\"\n")                                       // getter locator
                .contains("  select text@\"Large\" css@'select[id=\"size\"]'\n")                        // tag#id without '#'+letter
                .contains("  goto ${baseUrl}/logout\n}")                                                // fixture teardown
                .contains("skip subtest \"checkout / legacy coupon flow\"")
                .contains("  ??~ id@total text =\"₹ 1,200.00\"\n")
                .contains("@call \"checkout / buyer signs in\"\n@call \"checkout / adds two items\"\n");
        assertThat(r.variables).containsEntry("baseUrl", "https://shop.example.test");
        assertThat(r.unsupported).anyMatch(u -> java.util.Objects.equals(u.location, "line 110") && u.reason.contains("control flow"));
        ImportResult i = run("playwright|corpus/playwright/imported-pages.spec.ts");
        assertThat(i.unsupported).anyMatch(u -> u.reason.contains("defined in another file"))
                .anyMatch(u -> u.construct.equals("fixture 'adminSession'"));
        assertThat(i.content).doesNotContain("beforeAll");                                          // console.log only: noted, no empty hook
    }
}
