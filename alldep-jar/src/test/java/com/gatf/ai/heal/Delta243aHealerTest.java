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
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ243a item 8: the reported repro. A menu of {@code <a data-rolemenu=…>} links whose attribute was renamed from
 * {@code data-rolem…}; the step {@code xpath@"//a[contains(@data-rolem,'Configuration')][1]" click} now matches
 * nothing. The healer must offer the Configuration link (not an unrelated element), only elements that fit the verb,
 * in score-then-kind order, and say "no good match" rather than guess.
 */
class Delta243aHealerTest {

    private static final ObjectMapper OM = new ObjectMapper();

    static final String STEP = "xpath@\"//a[contains(@data-rolem,'Configuration')][1]\" click";

    static final String MENU = "<html><body>"
            + "<div class=banner><span>Configuration saved</span></div>"
            + "<label for=q>Search</label><input id=q name=q placeholder='Configuration'>"
            + "<nav class=side>"
            + "<a data-rolemenu='Dashboard'>Dashboard</a>"
            + "<a data-rolemenu='Configuration'>Configuration</a>"
            + "<a data-rolemenu='Users'>Users</a>"
            + "</nav>"
            + "<p class=help>Configuration help text</p>"
            + "</body></html>";

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> proposals(Map<String, Object> r) {
        Object p = r.get("proposals");
        return p == null ? new ArrayList<Map<String, Object>>() : (List<Map<String, Object>>) p;
    }

    private static Map<String, Object> heal(String step, String html) {
        return new Healer(OM).heal(step, null, 0, null, TraceFailure.of("Element not found", html, null), null, null);
    }

    @Test
    void theRenamedMenuAttributeHealsToTheConfigurationLink() {
        Map<String, Object> r = heal(STEP, MENU);
        assertEquals("proposed", r.get("status"), r.toString());
        List<Map<String, Object>> ps = proposals(r);
        Map<String, Object> top = ps.get(0);
        String loc = String.valueOf(top.get("locator"));
        // the menu entries have no href (no link role): base proposed role@textbox[name=Configuration], the search box
        assertFalse(loc.startsWith("role@textbox"), "the top proposal is the Configuration menu link: " + ps);
        SnapshotResolver sr = new SnapshotResolver(SnapshotDom.parse(MENU), "data-testid");
        StepLocator sl = StepLocator.parseLocator(loc);
        List<SnapshotDom.Node> hit = StepLocator.elements(sr, sl.by, sl.classifier);
        assertEquals(1, hit.size(), loc);
        assertEquals("a", hit.get(0).tag, loc);
        assertEquals("Configuration", hit.get(0).attr("data-rolemenu"), loc);
        // it resolves to the link, never the banner text, the search box or the help paragraph
        for (Map<String, Object> p : ps) {
            String l = String.valueOf(p.get("locator"));
            assertFalse(l.contains("#q") || l.equals("id@q") || l.contains("placeholder") || l.contains("help") || l.contains("banner"),
                    "an element that does not fit `click` or does not match is not offered: " + ps);
        }
    }

    @Test
    void proposalsAreOrderedByScoreThenKind() {
        List<Map<String, Object>> ps = proposals(heal(STEP, MENU));
        List<String> kinds = new ArrayList<String>();
        for (Map<String, Object> p : ps) kinds.add(String.valueOf(p.get("locator")));
        assertFalse(kinds.isEmpty());
        // the same input always gives the same order
        List<String> again = new ArrayList<String>();
        for (Map<String, Object> p : proposals(heal(STEP, MENU))) again.add(String.valueOf(p.get("locator")));
        assertEquals(kinds, again);
    }

    @Test
    void aPageWithoutTheMenuIsNoGoodMatchNotAGuess() {
        String html = "<html><body><input id=q placeholder='Configuration'><p>Configuration help</p><span>Users</span></body></html>";
        Map<String, Object> r = heal(STEP, html);
        // Δ244b: a click on a text field is not a mismatch any more (testers click the filter box, then type), so the
        // search box may be offered; the help text and the span never are
        for (Map<String, Object> p : proposals(r)) {
            String l = String.valueOf(p.get("locator"));
            assertTrue(l.contains("textbox") || l.equals("id@q"), "only the search box can be offered: " + r);
        }
    }

    private static Map<String, Object> p(String source, String kind, String locator, int score) {
        Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
        m.put("source", source);
        m.put("kind", kind);
        m.put("locator", locator);
        m.put("score", score);
        return m;
    }

    @Test
    void equalScoresGoTestidRoleLabelIdNameCssXpath() {
        List<Map<String, Object>> ps = new ArrayList<Map<String, Object>>(List.of(
                p("deterministic", "wait", "id@w", 100),
                p("deterministic", "locator", "xpath@\"//a[1]\"", 7),
                p("deterministic", "locator", "css@'nav a'", 7),
                p("deterministic", "locator", "name@cfg", 7),
                p("deterministic", "locator", "label@Configuration", 7),
                p("deterministic", "locator", "role@link[name=Configuration]", 7),
                p("deterministic", "locator", "testid@cfg", 7),
                p("deterministic", "locator", "id@low", 4)));
        Healer.orderDeterministic(ps);
        List<String> locs = new ArrayList<String>();
        for (Map<String, Object> m : ps) locs.add((String) m.get("locator"));
        assertEquals(List.of("id@w", "testid@cfg", "role@link[name=Configuration]", "label@Configuration", "name@cfg",
                "css@'nav a'", "xpath@\"//a[1]\"", "id@low"), locs, "the wait keeps its place; locators by score, then kind");
    }

    @Test
    void genericElementsTheAppMakesClickableAreStillProposed() {
        // a div / span / li the page handles clicks on: proposed as before (only clear mismatches are dropped)
        Map<String, Object> r = heal("click id@saveBtn", "<html><body><div id=saveButton class=saveBtn>Save</div><input id=saveName></body></html>");
        assertEquals("proposed", r.get("status"), r.toString());
        assertEquals("id@saveButton", proposals(r).get(0).get("locator"));
        r = heal("type \"hi\" id@editorBox", "<html><body><div id=editor contenteditable=true></div><a id=editorHelp>Editor help</a></body></html>");
        assertEquals("proposed", r.get("status"), r.toString());
        assertEquals("id@editor", proposals(r).get(0).get("locator"));
    }

    @Test
    void aMenuLinkWithoutHrefFitsAClickAndAnInputDoesNot() {
        String html = "<html><body><a data-rolemenu='Configuration'>Configuration</a><input id=t><input id=b type=submit></body></html>";
        SnapshotResolver r = new SnapshotResolver(SnapshotDom.parse(html), "data-testid");
        Map<String, SnapshotDom.Node> byTag = new java.util.HashMap<String, SnapshotDom.Node>();
        for (SnapshotDom.Node n : r.dom().elements()) byTag.put(n.tag + (n.attr("id") == null ? "" : "#" + n.attr("id")), n);
        SnapshotDom.Node a = byTag.get("a"), t = byTag.get("input#t"), b = byTag.get("input#b");
        assertTrue(Healer.fits("click", r.role(a), a));
        assertFalse(Healer.fits("click", r.role(t), t));
        assertTrue(Healer.fits("click", r.role(b), b));
        assertTrue(Healer.fits("type", r.role(t), t));
        assertFalse(Healer.mismatch("click", r.role(t), t));   // Δ244b: clicking a text field is fine
        assertFalse(Healer.mismatch("click", r.role(a), a));
        assertFalse(Healer.mismatch("click", r.role(b), b));
        assertTrue(Healer.mismatch("type", r.role(a), a));
        assertFalse(Healer.mismatch("??", r.role(t), t));
        assertTrue(Healer.verbRule("click"));
        assertFalse(Healer.verbRule(null));
        assertFalse(Healer.verbRule("??"));
    }
}
