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

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.selenium.Command;

/** Δ190 — manual cases (xlsx/csv) → seleasy skeleton: parses with Command, round-trips, carries hostile text safely. */
class SelSkeletonTest {

    @TempDir
    Path dir;

    /** {@code Command.validateSel} on one script in a scratch project (the codegen corpus' config). */
    static Map<String, Object> validate(String name, String text) throws Exception {
        Path work = Paths.get("target", "docs-skeleton-validate").toAbsolutePath();
        Path tests = work.resolve("tests");
        Files.createDirectories(tests);
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), work.resolve("gatf-config.xml"), StandardCopyOption.REPLACE_EXISTING);
        Files.write(tests.resolve(name), text.getBytes(StandardCharsets.UTF_8));
        String res = Command.validateSel(new String[] { "-validate-sel", "tests" + File.separator + name, "gatf-config.xml", work.toString() }, null, false);
        @SuppressWarnings("unchecked")
        Map<String, Object> m = new ObjectMapper().readValue(res, Map.class);
        return m;
    }

    static final String HOSTILE = "Type $v{secret} and #set($x = 1) then \"quoted\" \\u0041 back\\slash */ end";

    private List<String[]> sheet() {
        List<String[]> rows = new ArrayList<String[]>();
        rows.add(TestDoc.COLUMNS);
        rows.add(new String[] { "TC-1A2B3C4D", "web/login", "", "Login works", "UI", "P1", "@smoke", "REQ-1, REQ-2", "Happy path", "1. A user exists",
                "1. Open the login page\n2. Enter the user's name\n3. Press Sign in", "1. The form shows\n2. \n3. The dashboard opens", "", "", "" });
        rows.add(new String[] { "", "web/login", "", "Hostile text", "UI", "", "", "", "", "", "1. " + HOSTILE + "\n2. Line break", "1. Shows $p{x} ]]#", "", "", "" });
        rows.add(new String[] { "LEGACY-9", "", "", "open", "UI", "", "", "", "", "", "", "", "", "", "" });
        return rows;
    }

    @Test
    void skeletonParsesWithCommandAndRoundTrips() throws Exception {
        // the generator's own xlsx is the input format
        Path x = dir.resolve("cases.xlsx");
        Sheets.writeXlsx(x, List.of(new Sheets.Sheet("Test Cases", TestDoc.COLUMNS, sheet().subList(1, sheet().size()), new int[] { 12 })));
        List<SelSkeleton.Case> cases = SelSkeleton.read(Sheets.readXlsx(x));
        assertThat(cases).extracting(c -> c.title).containsExactly("Login works", "Hostile text", "open");
        SelSkeleton.Result r = SelSkeleton.write(cases, "cases.xlsx", null);
        assertThat(r.files.keySet()).containsExactly("web/login.sel", "manual.sel");
        assertThat(r.cases).isEqualTo(3);

        for (Map.Entry<String, String> e : r.files.entrySet()) {
            Map<String, Object> v = validate(e.getKey().replace('/', '-'), e.getValue());
            assertThat(v.get("status")).as(e.getKey() + ": " + v.get("error") + "\n" + e.getValue()).isEqualTo("SUCCESS");
        }

        String login = r.files.get("web/login.sel");
        assertThat(login).contains("// @id:TC-1A2B3C4D @REQ-1 @REQ-2 @P1 @smoke", "subtest \"Login works\"", "@call \"Login works\"",
                "    // Step 2: Enter the user's name", "    warn \"TODO Enter the user's name\"", "    warn \"TODO check: The dashboard opens\"");
        // hostile text: never a live Velocity reference, quote or line break inside a step value
        assertThat(login).doesNotContain("warn \"TODO Type $v{").contains("// Step 1: " + HOSTILE.replace("\\", "\\"));
        assertThat(r.skippedValues).isEqualTo(2);   // $v{ and $p{ are refused by PickLocator.stepValue: comment only
        assertThat(r.files.get("manual.sel")).contains("subtest \"case open\"");   // a keyword-prefix title is renamed

        // documenting the skeleton gives the cases back: IDs (via @id:), titles, steps and checks
        Path back = dir.resolve("login.sel");
        Files.writeString(back, login);
        SelDocs.Report rep = new SelDocs.Report();
        List<TestDoc> ds = SelDocs.fromScript(back, "web/login.sel", "web", new SelDocs.Options(), rep);
        assertThat(rep.unknown).isEmpty();
        TestDoc d = ds.stream().filter(t -> "Login works".equals(t.name)).findFirst().get();
        assertThat(d.explicitId).isEqualTo("TC-1A2B3C4D");
        assertThat(d.requirements).containsExactly("REQ-1", "REQ-2");
        assertThat(d.priority).isEqualTo("P1");
        assertThat(d.steps).containsExactly("Open the login page", "Enter the user's name", "Press Sign in");
        assertThat(d.expected).containsExactly("(step 1) The form shows", "(step 3) The dashboard opens");
        StableIds.assign(ds);
        assertThat(d.id).isEqualTo("TC-1A2B3C4D");
    }

    @Test
    void stepsOneRowEachAreGroupedIntoTheirCase() {
        List<String[]> rows = new ArrayList<String[]>();
        rows.add(new String[] { "Title", "Section", "Steps (Step)", "Steps (Expected Result)" });
        rows.add(new String[] { "Checkout", "Shop > Cart", "Open the cart", "Cart shows" });
        rows.add(new String[] { "", "", "Pay", "Paid" });
        List<SelSkeleton.Case> cs = SelSkeleton.read(rows);
        assertThat(cs).hasSize(1);
        assertThat(cs.get(0).module).isEqualTo("Shop/Cart");
        assertThat(cs.get(0).steps).containsExactly("Open the cart", "Pay");
        assertThat(cs.get(0).expected).containsExactly("Cart shows", "Paid");
    }

    @Test
    void aiFillIsGatedAndRewritten() throws Exception {
        assertThat(SelSkeleton.gate("click id@\"login\"")).isEqualTo("click id@\"login\"");
        assertThat(SelSkeleton.gate("type 'bob' css@'#user'")).isEqualTo("type \"bob\" css@\"#user\"");
        assertThat(SelSkeleton.gate("```\ngoto https://shop.test/login\n```")).isEqualTo("goto https://shop.test/login");
        assertThat(SelSkeleton.gate("?? text@'Welcome'")).isEqualTo("?? text@\"Welcome\"");
        assertThat(SelSkeleton.gate("?? id@'h' text ='Hi $v{x}'")).isNull();             // a Velocity reference in a value
        assertThat(SelSkeleton.gate("type '$!{x}' id@'q'")).isEqualTo("type \"#[[$!{x}]]#\" id@\"q\"");   // $ only literal
        for (String bad : new String[] { "exec System.exit(0)", "execjs 'alert(1)'", "var x plugin curl get http://x", "curl get http://evil",
                "include other.sel", "<<<", "click id@x\nexec y", "goto javascript:alert(1)", "click jq@'#a'", "click id@'a' // c", "NONE",
                "??10 id@'x' click", "nowait click id@'x'", "subtest \"s\"", "api \"x.xml\"" }) {
            assertThat(SelSkeleton.gate(bad)).as(bad).isNull();
        }

        // filled lines parse, a rejected reply keeps the TODO, the call budget holds
        List<SelSkeleton.Case> cs = SelSkeleton.read(sheet());
        int[] asked = { 0 };
        SelSkeleton.Result r = SelSkeleton.write(cs.subList(0, 1), "x.csv", p -> {
            asked[0]++;
            return p.contains("Open the login page") ? "goto https://shop.test/login" : p.contains("Press Sign in") ? "exec doEvil()" : "type 'bob' id@'user'";
        });
        assertThat(asked[0]).isEqualTo(3);
        assertThat(r.aiFilled).isEqualTo(2);
        assertThat(r.aiRejected).isEqualTo(1);
        String s = r.files.get("web/login.sel");
        assertThat(s).contains("    goto https://shop.test/login", "    type \"bob\" id@\"user\"", "    warn \"TODO Press Sign in\"").doesNotContain("doEvil");
        assertThat(validate("ai.sel", s).get("status")).isEqualTo("SUCCESS");
    }
}
