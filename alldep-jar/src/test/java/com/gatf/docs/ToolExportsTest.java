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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.TestCase;

/** Δ190 — each tool export against its importer's documented columns (fixture), its row layout, and no secrets. */
class ToolExportsTest {

    @TempDir
    Path dir;

    private static JsonNode specs() throws Exception {
        return new ObjectMapper().readTree(Paths.get(ToolExportsTest.class.getResource("/docs/tm/importer-specs.json").toURI()).toFile());
    }

    static final String SECRET = "s3cr3t-T0KEN-value";

    private static List<TestDoc> docs() throws Exception {
        List<TestDoc> ds = new ArrayList<TestDoc>(SelDocs.fromScript(Paths.get(ToolExportsTest.class.getResource("/docs/checkout.sel").toURI()),
                "ui/checkout.sel", "ui", TestDoc.DEFAULT_REQ));
        TestCase tc = new TestCase();
        tc.setName("Create order @REQ-300 @p0");
        tc.setMethod("POST");
        tc.setBaseUrl("https://api.test");
        tc.setUrl("/orders?api_key=" + SECRET + "&page=2");
        tc.getHeaders().put("Authorization", "Bearer " + SECRET);
        tc.getHeaders().put("Accept", "application/json");
        tc.setContent("{\"item\": 1, \"password\": \"" + SECRET + "\"}");
        tc.setExpectedResCode(201);
        tc.setSourcefileName("api/orders.xml");
        ds.add(ApiDocs.from(tc, "api", TestDoc.DEFAULT_REQ));
        StableIds.assign(ds);
        return ds;
    }

    private static void covers(String[] header, JsonNode spec) {
        List<String> h = Arrays.asList(header);
        for (JsonNode c : spec.path("required")) assertThat(h).as("required column").contains(c.asText());
        List<String> known = new ArrayList<String>();
        for (JsonNode c : spec.path("required")) known.add(c.asText());
        for (JsonNode c : spec.path("optional")) known.add(c.asText());
        for (String c : h) if (!c.equals("GATF ID") && !c.equals("Requirements")) assertThat(known).as("column the importer documents").contains(c);
    }

    @Test
    void columnsMatchEachImportersSpec() throws Exception {
        JsonNode s = specs();
        covers(ToolExports.TESTRAIL, s.path("testrail"));
        covers(ToolExports.XRAY, s.path("xray-csv"));
        covers(ToolExports.ZEPHYR, s.path("zephyr"));
        covers(ToolExports.AZURE, s.path("azure"));
        ToolExports.Options o = new ToolExports.Options();
        o.azureAreaPath = "Shop\\Web";
        covers(ToolExports.azureHeader(o), s.path("azure"));
    }

    @Test
    void rowLayoutsFollowTheImporters() throws Exception {
        JsonNode s = specs();
        List<TestDoc> ds = docs();
        ToolExports.Options o = new ToolExports.Options();
        TestDoc pay = ds.get(1);
        o.toolIds.put(pay.id, "C1234");

        // TestRail: a case starts at a non-empty Title, its steps continue on rows with an empty Title
        List<String[]> tr = ToolExports.testrail(ds, o);
        int cases = 0;
        for (String[] r : tr) if (!r[1].isEmpty()) cases++;
        assertThat(cases).isEqualTo(ds.size());
        String[] first = tr.stream().filter(r -> r[1].equals("pay by card")).findFirst().get();
        assertThat(first[0]).isEqualTo("C1234");
        assertThat(first[8]).isEqualTo("Click #cart");
        assertThat(first[10]).isEqualTo(pay.id);
        assertThat(tr.stream().filter(r -> r[9].equals("\"div.ok\" (css) has text \"Paid, thanks\"")).findFirst().get()[8])
                .isEqualTo("Enter \"4111 1111\" into \"input.card\" (css)");   // expected result on its own step's row
        for (String[] r : tr) assertThat(s.path("testrail").path("priorities").toString()).contains("\"" + r[5] + "\"");

        // Xray: Issue Id groups a case's rows; every row says Manual
        List<String[]> x = ToolExports.xray(ds, o);
        assertThat(x.stream().map(r -> r[0]).distinct().count()).isEqualTo(ds.size());
        for (String[] r : x) assertThat(r[2]).isEqualTo(s.path("xray-csv").path("testType").asText());
        assertThat(x.stream().filter(r -> r[3].equals("pay by card")).findFirst().get()[1]).isEqualTo("C1234");

        // Zephyr: Name on a case's first row only
        List<String[]> z = ToolExports.zephyr(ds, o);
        assertThat(z.stream().filter(r -> !r[0].isEmpty()).count()).isEqualTo(ds.size());
        assertThat(z.get(0)[3]).isEqualTo("/ui");

        // Azure: ID / Work Item Type / Title on every row, Test Step numbered from 1 per case, State Design
        List<String[]> a = ToolExports.azure(ds, o);
        int expect = 1;
        String title = null;
        for (String[] r : a) {
            assertThat(r[1]).isEqualTo(s.path("azure").path("workItemType").asText());
            assertThat(r[7]).isEqualTo(s.path("azure").path("state").asText());
            assertThat(r[2]).isNotEmpty();
            if (!r[2].equals(title)) { title = r[2]; expect = 1; }
            assertThat(r[3]).isEqualTo(String.valueOf(expect++));
        }
        assertThat(a.stream().filter(r -> r[2].equals("Create order")).findFirst().get()[8]).isEqualTo("1");   // @p0

        // Xray JSON: the bulk-import keys
        ObjectMapper om = new ObjectMapper();
        JsonNode j = ToolExports.xrayJson(ds, o, om);
        assertThat(j).hasSize(ds.size());
        JsonNode t = j.get(1);
        assertThat(t.path("testtype").asText()).isEqualTo("Manual");
        assertThat(t.path("fields").path("summary").asText()).isEqualTo("pay by card");
        assertThat(t.path("update_key").asText()).isEqualTo("C1234");
        assertThat(t.path("xray_test_repository_folder").asText()).isEqualTo("ui");
        for (JsonNode st : t.path("steps")) for (JsonNode k : specs().path("xray-json").path("stepKeys")) assertThat(st.has(k.asText())).isTrue();
        assertThat(t.path("fields").path("labels").get(0).asText()).isEqualTo("gatf-" + pay.id);
    }

    @Test
    void everyOutputIsFreeOfSecrets() throws Exception {
        TestDocsGenerator.Options o = new TestDocsGenerator.Options();
        o.outDir = dir;
        o.exports = ToolExports.parse("all");
        TestDocsGenerator.Outcome r = TestDocsGenerator.write(docs(), o);
        assertThat(r.written).hasSize(7 + 5);
        try (Stream<Path> w = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) w.filter(Files::isRegularFile)::iterator) {
                String text = p.toString().endsWith(".xlsx") ? String.join("\n", Sheets.readXlsx(p).stream().map(x -> String.join("|", x)).toList())
                        : new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
                assertThat(text).as(p.getFileName().toString()).doesNotContain(SECRET);
            }
        }
        String csv = Files.readString(dir.resolve("gatf-testcases.csv"));
        assertThat(csv).contains("Authorization: ****", "api_key=****", "\"\"password\"\": \"\"****\"\"", "Accept: application/json", "page=2");
    }

    @Test
    void exportNamesAndIdMap() throws Exception {
        assertThat(ToolExports.parse("xray, testrail")).containsExactly("xray-csv", "xray-json", "testrail");
        assertThatThrownBy(() -> ToolExports.parse("jira")).hasMessageContaining("unknown tool 'jira'");
        Path m = dir.resolve("ids.csv");
        Files.writeString(m, "gatf_id,tool_id\nTC-1,C10\nTC-2,SHOP-5\n");
        assertThat(ToolExports.readIdMap(m)).containsEntry("TC-1", "C10").containsEntry("TC-2", "SHOP-5").hasSize(2);
    }

    @Test
    void redaction() {
        assertThat(DocsRedact.url("https://u:pw@h/x?token=a&q=1&client_secret=b")).isEqualTo("https://u:****@h/x?token=****&q=1&client_secret=****");
        assertThat(DocsRedact.header("X-Api-Key", "k")).isEqualTo("****");
        assertThat(DocsRedact.header("Content-Type", "a/b")).isEqualTo("a/b");
        assertThat(DocsRedact.body("<login><user>a</user><ns:password>p</ns:password></login>")).isEqualTo("<login><user>a</user><ns:password>****</ns:password></login>");
        assertThat(DocsRedact.body("user=a&password=b&x=1")).isEqualTo("user=a&password=****&x=1");
        assertThat(DocsRedact.body("{\"apiKey\": 123, \"name\": \"n\"}")).isEqualTo("{\"apiKey\": \"****\", \"name\": \"n\"}");
    }
}
