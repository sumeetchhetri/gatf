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
package com.gatf.ai.heal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ244b (F): Heal against the testers' locator styles. Each fixture is a page after an app change (renamed class,
 * renamed data attribute, moved index, changed text); the element the step meant must come first.
 */
class Delta244bHealerTest {

    private static final ObjectMapper OM = new ObjectMapper();

    static Map<String, Object> heal(String step, String html) {
        return new Healer(OM).heal(step, null, 0, null, TraceFailure.of("Element not found", html, null), null, null);
    }

    static List<Map<String, Object>> proposals(Map<String, Object> r) {
        return Delta243aHealerTest.proposals(r);
    }

    /** The element the top proposal resolves to in {@code html}, as {@code tag#id} / {@code tag.n} (n-th of its tag). */
    static String topTarget(Map<String, Object> r, String html) {
        List<Map<String, Object>> ps = proposals(r);
        assertFalse(ps.isEmpty(), "no proposal: " + r);
        return target(String.valueOf(ps.get(0).get("locator")), html);
    }

    static String target(String loc, String html) {
        SnapshotResolver sr = new SnapshotResolver(SnapshotDom.parse(html), "data-testid");
        StepLocator sl = StepLocator.parseLocator(loc);
        List<SnapshotDom.Node> hit = StepLocator.elements(sr, sl.by, sl.classifier);
        assertEquals(1, hit.size(), loc);
        SnapshotDom.Node n = hit.get(0);
        if (n.attr("id") != null) return n.tag + "#" + n.attr("id");
        int k = 0;
        for (SnapshotDom.Node x : sr.dom().elements()) {
            if (x.tag.equals(n.tag)) k++;
            if (x == n) break;
        }
        return n.tag + "." + k;
    }

    // ------------------------------------------------------------------ the 243a regression: clicking an input

    static final String FILTER = "<html><body><div class=toolbar>"
            + "<input id=addServiceFilterBox placeholder='Filter services'>"
            + "<button id=addServiceBtn>Add service</button></div></body></html>";

    @Test
    void clickingAFilterBoxIsHealedAgain() {
        // base (243a): "a text field is a mismatch for click", so the renamed filter box got no proposal at all
        Map<String, Object> r = heal("??- xpath@\"//*[@id='addServiceFilter']\" click", FILTER);
        assertEquals("proposed", r.get("status"), r.toString());
        assertEquals("input#addServiceFilterBox", topTarget(r, FILTER));
        r = heal("??- xpath@\"//*[@id='addServiceFilter']\" type \"!Service9!\"", FILTER);
        assertEquals("input#addServiceFilterBox", topTarget(r, FILTER));
    }

    @Test
    void clickOnAnOptionOrADropDownIsNeverAMismatch() {
        String html = "<html><body><select id=svcType><option>Lab</option><option>Radiology</option><option>Pharmacy</option></select></body></html>";
        SnapshotResolver r = new SnapshotResolver(SnapshotDom.parse(html), "data-testid");
        for (SnapshotDom.Node n : r.dom().elements()) {
            if (n.tag.equals("select") || n.tag.equals("option")) assertFalse(Healer.mismatch("click", r.role(n), n), n.tag);
        }
        Map<String, Object> h = heal("xpath@\"//select[@id='svc']/option[2]\" click", html);
        assertEquals("option.2", topTarget(h, html), "the 2nd option of the renamed drop-down, never the drop-down: " + h);
    }

    @Test
    void onlyTheClearMismatchesAreLeft() {
        String html = "<html><body><a id=l href='#'>x</a><button id=b>x</button><input id=c type=checkbox><input id=t>"
                + "<input id=f type=file><select id=s></select><textarea id=ta></textarea><div id=d role=listbox></div><div id=g></div></body></html>";
        SnapshotResolver r = new SnapshotResolver(SnapshotDom.parse(html), "data-testid");
        java.util.Map<String, SnapshotDom.Node> by = new java.util.HashMap<String, SnapshotDom.Node>();
        for (SnapshotDom.Node n : r.dom().elements()) if (n.attr("id") != null) by.put(n.attr("id"), n);
        String[][] want = {
                // verb, id, mismatch?
                { "type", "l", "true" }, { "type", "b", "true" }, { "type", "c", "true" }, { "type", "t", "false" }, { "type", "s", "false" },
                { "type", "ta", "false" }, { "clear", "b", "true" }, { "type", "f", "false" },
                { "select", "s", "false" }, { "select", "d", "false" }, { "select", "g", "true" }, { "select", "t", "true" },
                { "upload", "f", "false" }, { "upload", "t", "true" },
                { "click", "t", "false" }, { "click", "s", "false" }, { "click", "ta", "false" }, { "click", "g", "false" }, { "hover", "t", "false" } };
        for (String[] w : want) {
            SnapshotDom.Node n = by.get(w[1]);
            assertEquals(Boolean.parseBoolean(w[2]), Healer.mismatch(w[0], r.role(n), n), w[0] + " " + w[1]);
        }
    }

    // ------------------------------------------------------------------ one fixture per locator style

    @Test
    void longContainsClassLocator() {
        String html = "<html><body><div class=toolbar><button class='btn btn-cancel'>Cancel</button>"
                + "<button class='btn btn-primary btn-store-config'>Save configuration</button></div>"
                + "<input id=search placeholder='Search'></body></html>";
        Map<String, Object> r = heal("??- xpath@\"//*[contains(@class,'btn-save-config')]\" click", html);
        assertEquals("button.2", topTarget(r, html), r.toString());
    }

    @Test
    void showAllMenusLink() {
        String html = "<html><body><nav><a class='menu-link'>Home</a><a class='menu-link show-all-menu'>All menus</a>"
                + "<a class='menu-link'>Help</a></nav></body></html>";
        Map<String, Object> r = heal("click xpath@\"//a[contains(@class,'showAllMenus')]\"", html);
        assertEquals("a.2", topTarget(r, html), r.toString());
    }

    @Test
    void renamedDataAttributes() {
        String html = "<html><body><ul><li data-module='Reports'>Reports</li><li data-module='Billing'>Billing</li></ul>"
                + "<nav><a data-rolemenu='Users'>Users</a><a data-rolemenu='Configuration'>Configuration</a></nav></body></html>";
        Map<String, Object> r = heal("??+ xpath@\"//li[@data-modulename='Billing']\" click", html);
        assertEquals("li.2", topTarget(r, html), r.toString());
        r = heal("??- xpath@\"//*[@data-rolem='Configuration']\" click", html);
        assertEquals("a.2", topTarget(r, html), r.toString());
    }

    static final String VITALS = "<html><body>"
            + "<div data-vitaltype='Pulse'><label>Pulse</label><input><input></div>"
            + "<div data-vitaltype='SPO2'><label>SpO2</label><input><input></div>"
            + "</body></html>";

    @Test
    void indexedContainerLocatorPicksTheNthInputOfTheRenamedContainer() {
        // the data value changed case (Spo2 -> SPO2): the 2nd input of the SPO2 block, not the block, not Pulse's
        Map<String, Object> r = heal("??- xpath@\"(//div[@data-vitaltype='Spo2']/.//input)[2]\" type \"9\"", VITALS);
        assertEquals("input.4", topTarget(r, VITALS), r.toString());
        r = heal("??- xpath@(//div[@data-vitaltype='Spo2']/.//input)[2] clear", VITALS);
        assertEquals("input.4", topTarget(r, VITALS), r.toString());
    }

    @Test
    void aTemplatedLocatorIsNeverFrozen() {
        String html = "<html><body><div id=row-5><input id=qty-5></div></body></html>";
        for (String step : new String[] { "\t??- xpath@\"//div[@id='${indent}']//input\" click", "click xpath@\"//div[@id='row-$v{i}']\"",
                "xpath@\"(//tr)[@{index}]\" click" }) {
            Map<String, Object> r = heal(step, html);
            assertEquals("not-healable", r.get("status"), step + " → " + r);
            assertTrue(String.valueOf(r.get("reason")).contains("freeze"), String.valueOf(r.get("reason")));
            assertTrue(proposals(r).isEmpty());
        }
    }

    @Test
    void theRewrittenLineKeepsPrefixActionArgumentsAndIndentation() {
        Map<String, Object> r = heal("\t\t??- xpath@\"//*[@id='addServiceFilter']\" type \"!Service9!\"", FILTER);
        assertFalse(proposals(r).isEmpty(), r.toString());
        for (Map<String, Object> p : proposals(r)) {
            @SuppressWarnings("unchecked")
            List<String> lines = (List<String>) p.get("lines");
            String l = lines.get(lines.size() - 1);
            assertTrue(l.startsWith("\t\t??- ") && l.endsWith(" type \"!Service9!\""), l);
        }
    }

    @Test
    void containerTagsAreTheNonFinalSteps() {
        assertEquals(Set.of("div"), Healer.containerTags("xpath", "(//div[@data-vitaltype='Spo2']/.//input)[2]"));
        assertEquals(Set.of("select"), Healer.containerTags("xpath", "//select[@id='s']/option[2]"));
        assertEquals(Set.of(), Healer.containerTags("xpath", "//*[contains(@class,'a/b')]"));
        assertEquals(Set.of(), Healer.containerTags("xpath", "//div/*"));
        assertEquals(Set.of(), Healer.containerTags("xpath", "//a | //b/c"));
        assertEquals(Set.of(), Healer.containerTags("css", "div > input"));
        assertEquals(Set.of("ul"), Healer.containerTags("xpath", "//ul/li[text()='x/y']"));
        assertEquals(2, Healer.trailingIndex("(//a)[2]"));
        assertEquals(3, Healer.trailingIndex("//select/option[ 3 ]"));
        assertEquals(0, Healer.trailingIndex("//a[@x='2']"));
        assertTrue(Healer.templated("//a[${x}]") && Healer.templated("$v{y}") && Healer.templated("//tr[@{i}]"));
        assertFalse(Healer.templated("//a[@id='x']"));
    }

    // ------------------------------------------------------------------ source: a stale trace says so

    @Test
    void aTraceOlderThanTheScriptWhoseStepIsGoneIsStale(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        java.nio.file.Path trace = RecordedFailure.record(dir);
        java.nio.file.Path sel = dir.resolve("checkout.sel");
        List<String> edited = new ArrayList<String>(RecordedFailure.SCRIPT);
        edited.set(RecordedFailure.FAILING_LINE - 1, "click id@place-order-now");   // fixed by hand after the run
        java.nio.file.Files.write(sel, (String.join("\n", edited) + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
        java.nio.file.Files.setLastModifiedTime(sel, java.nio.file.attribute.FileTime.fromMillis(java.nio.file.Files.getLastModifiedTime(trace).toMillis() + 60_000));
        HealRun.Script script = HealRun.readScript(sel, "checkout.sel");
        HealRun.BadInput e = org.junit.jupiter.api.Assertions.assertThrows(HealRun.BadInput.class, () -> HealRun.heal(trace, script, null, null, null, OM));
        assertTrue(e.getMessage().contains("older than checkout.sel") && !e.getMessage().contains("\n"), e.getMessage());
        // the same edit in a script that is not newer than the trace: the plain "pass step" message, as before
        java.nio.file.Files.setLastModifiedTime(sel, java.nio.file.attribute.FileTime.fromMillis(java.nio.file.Files.getLastModifiedTime(trace).toMillis() - 60_000));
        e = org.junit.jupiter.api.Assertions.assertThrows(HealRun.BadInput.class, () -> HealRun.heal(trace, HealRun.readScript(sel, "checkout.sel"), null, null, null, OM));
        assertTrue(e.getMessage().contains("pass step"), e.getMessage());
    }

    // ------------------------------------------------------------------ no base proposal disappears

    /**
     * The verb-fit filter (243a's rule, narrowed here) is the only thing that drops a proposal for a step without a
     * variable or a container: with it off, every proposal is still given unless the new rule names it a mismatch.
     * (The real pre-243a comparison, run against the base classes, is in the DELTA md: its only other losses are the
     * two rules this card adds on purpose: a templated locator, and a container named by the locator.)
     */
    @Test
    void everyProposalThePre243aHealerGaveIsStillGivenUnlessAClearMismatch() {
        String[][] cases = {
                { "click id@saveBtn", "<html><body><div id=saveButton class=saveBtn>Save</div><input id=saveName></body></html>" },
                { "??- xpath@\"//*[@id='addServiceFilter']\" click", FILTER },
                { "xpath@\"//select[@id='svc']/option[2]\" click", "<html><body><select id=svcType><option>A</option><option>B</option></select></body></html>" },
                { Delta243aHealerTest.STEP, Delta243aHealerTest.MENU },
                { "type \"x\" id@nameField", "<html><body><input id=nameFieldBox><a id=nameFieldHelp>Name field help</a><button id=nameFieldClear>Clear</button></body></html>" },
                { "click id@q", "<html><body><input id=q1 placeholder='Search'><button id=q2>Search</button></body></html>" } };
        for (String[] c : cases) {
            Healer base = new Healer(OM);
            base.verbFit = false;
            Map<String, Object> b = base.heal(c[0], null, 0, null, TraceFailure.of("Element not found", c[1], null), null, null);
            Map<String, Object> now = heal(c[0], c[1]);
            Set<String> have = new LinkedHashSet<String>();
            for (Map<String, Object> p : proposals(now)) have.add(String.valueOf(p.get("locator")));
            SnapshotResolver r = new SnapshotResolver(SnapshotDom.parse(c[1]), "data-testid");
            String verb = StepLocator.find(c[0]).verb();
            List<String> missing = new ArrayList<String>();
            for (Map<String, Object> p : proposals(b)) {
                String loc = String.valueOf(p.get("locator"));
                if (have.contains(loc)) continue;
                StepLocator sl = StepLocator.parseLocator(loc);
                List<SnapshotDom.Node> hit = sl == null ? null : StepLocator.elements(r, sl.by, sl.classifier);
                boolean dropped = hit != null && hit.size() == 1 && Healer.mismatch(verb, r.role(hit.get(0)), hit.get(0));
                if (!dropped) missing.add(loc);
            }
            assertTrue(missing.isEmpty(), c[0] + ": base proposals lost " + missing + " (base " + proposals(b) + ", now " + have + ")");
        }
    }
}
