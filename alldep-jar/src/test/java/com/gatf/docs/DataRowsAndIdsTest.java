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

import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.core.TestCase;

/** Δ190 — stable IDs and data-provider loop rows (table / expand). */
class DataRowsAndIdsTest {

    private static Path fixture(String name) throws Exception {
        return Paths.get(DataRowsAndIdsTest.class.getResource("/docs/" + name).toURI());
    }

    private static List<TestDoc> all() throws Exception {
        List<TestDoc> ds = new ArrayList<TestDoc>(SelDocs.fromScript(fixture("checkout.sel"), "ui/checkout.sel", "ui", TestDoc.DEFAULT_REQ));
        ds.addAll(SelDocs.fromScript(fixture("hooks.sel"), "ui/hooks.sel", "ui", TestDoc.DEFAULT_REQ));
        for (String n : new String[] { "Get user", "List users", "Get user" }) {   // two API cases sharing a name
            TestCase tc = new TestCase();
            tc.setName(n);
            tc.setUrl("/u");
            tc.setSourcefileName("api/users.xml");
            ds.add(ApiDocs.from(tc, "api", TestDoc.DEFAULT_REQ));
        }
        return ds;
    }

    private static Map<String, String> ids(List<TestDoc> ds) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        int dup = 0;
        for (TestDoc d : ds) m.put(d.type + "|" + d.source + "|" + d.name + ("Get user".equals(d.name) ? "#" + (dup++) : ""), d.id);
        return m;
    }

    @Test
    void idsStayStableWhenCasesAreReorderedOrAdded() throws Exception {
        List<TestDoc> a = all();
        StableIds.assign(a);
        for (TestDoc d : a) assertThat(d.id).matches("TC-[0-9A-F]{8}(-\\d+)?");
        assertThat(a.stream().map(d -> d.id).distinct().count()).isEqualTo(a.size());

        List<TestDoc> b = all();
        // reverse every case except the two same-named API cases (their order is what tells them apart), add one
        List<TestDoc> ui = new ArrayList<TestDoc>(b.subList(0, b.size() - 3));
        Collections.reverse(ui);
        List<TestDoc> api = new ArrayList<TestDoc>(b.subList(b.size() - 3, b.size()));
        TestDoc extra = new TestDoc();
        extra.type = "UI";
        extra.source = "ui/new.sel";
        extra.title = "new";
        List<TestDoc> reordered = new ArrayList<TestDoc>();
        reordered.add(extra);
        reordered.add(api.get(1));
        reordered.addAll(ui);
        reordered.add(api.get(0));
        reordered.add(api.get(2));
        StableIds.assign(reordered);
        assertThat(ids(reordered)).containsAllEntriesOf(ids(a));
        assertThat(api.get(2).id).isEqualTo(api.get(0).id + "-2");

        // sequential (the old numbering) stays available
        Traceability.number(reordered);
        assertThat(reordered.get(0).id).isEqualTo("TC-0001");
    }

    @Test
    void explicitIdTagWinsAndSeparatorsDoNotMatter() throws Exception {
        TestDoc d = new TestDoc();
        d.type = "UI";
        d.source = "ui\\a.sel";
        d.addTags("@id:LOGIN-7 @REQ-1", TestDoc.DEFAULT_REQ);
        TestDoc e = new TestDoc();
        e.type = "UI";
        e.source = "./ui/a.sel";
        TestDoc f = new TestDoc();
        f.type = "UI";
        f.source = "ui/a.sel";
        List<TestDoc> l = new ArrayList<TestDoc>(List.of(d, e));
        StableIds.assign(l);
        StableIds.assign(new ArrayList<TestDoc>(List.of(f)));
        assertThat(d.id).isEqualTo("LOGIN-7");
        assertThat(d.requirements).containsExactly("REQ-1");
        assertThat(d.tags).isEmpty();
        assertThat(e.id).isEqualTo(f.id);
    }

    private static SelDocs.Options opts(String mode) throws Exception {
        SelDocs.Options o = new SelDocs.Options();
        o.dataRows = mode;
        Map<String, String[]> providers = new LinkedHashMap<String, String[]>();
        providers.put("logins", new String[] { "com.gatf.executor.dataprovider.InlineValueTestDataProvider", "name,pass", "ann,a1", "ben,b2", "cy,c3" });
        o.data = DataRows.config(providers, fixture("data").toFile().getParentFile());
        return o;
    }

    @Test
    void dataLoopsGiveATableOrOneCasePerRow() throws Exception {
        SelDocs.Report r = new SelDocs.Report();
        List<TestDoc> table = SelDocs.fromScript(fixture("data-loops.sel"), "ui/data-loops.sel", "ui", opts("table"), r);
        assertThat(r.unknown).isEmpty();
        assertThat(table).extracting(d -> d.title).containsExactly("Data-driven login", "from config", "from sql");
        TestDoc file = table.get(0), cfg = table.get(1), sql = table.get(2);
        assertThat(file.dataColumns).containsExactly("user", "role");
        assertThat(file.dataRowsTable).containsExactly(List.of("alice", "admin"), List.of("bob, jr", "viewer"));
        assertThat(file.dataText()).isEqualTo("user | role\nalice | admin\nbob, jr | viewer");
        assertThat(file.preconditions).contains("Repeated for each data row of data file data/users.csv (2 rows, see Test Data)");
        assertThat(file.steps).startsWith("Open the chrome browser", "For each row of data file \"data/users.csv@header=true\" user,role:");
        assertThat(cfg.dataRowsTable).hasSize(3);
        assertThat(sql.dataColumns).isEmpty();
        assertThat(sql.preconditions).containsExactly("Data: rows of SQL query \"db\" \"select name from users\" name (read at run time)");

        List<TestDoc> exp = SelDocs.fromScript(fixture("data-loops.sel"), "ui/data-loops.sel", "ui", opts("expand"), new SelDocs.Report());
        // the script's loop is at its top level: one case per row; "from config" loops inside a subtest body at its top
        assertThat(exp).extracting(d -> d.title).containsExactly("Data-driven login [row 1]", "Data-driven login [row 2]",
                "from config [row 1]", "from config [row 2]", "from config [row 3]", "from sql");
        assertThat(exp.get(1).preconditions).contains("Data row 2 of data file data/users.csv: user=bob, jr, role=viewer");
        StableIds.assign(exp);
        assertThat(exp.stream().map(d -> d.id).distinct().count()).isEqualTo(exp.size());
    }

    @Test
    void providerRangeAndUnknownProviders() throws Exception {
        Map<String, String[]> providers = new LinkedHashMap<String, String[]>();
        providers.put("p", new String[] { "com.gatf.executor.dataprovider.InlineValueTestDataProvider", "a", "1", "2", "3", "4" });
        DataRows dr = DataRows.config(providers, null);
        assertThat(dr.rows("#provider", "\"p\" 1 3", null).rows).containsExactly(List.of("2"), List.of("3"));
        assertThat(dr.rows("#p", "p 2", null).rows).containsExactly(List.of("3"));
        assertThat(dr.rows("#provider", "\"nope\"", null)).isNull();
        assertThat(dr.rows("#sql", "db q a", null)).isNull();
        assertThat(dr.rows("#file", "\"$v{dir}/x.csv\" a", null)).isNull();   // templated: run time only
    }
}
