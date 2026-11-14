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
package com.gatf.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;

import com.gatf.export.ExportCatalog.Decision;
import com.gatf.export.ExportResult.Level;

/**
 * Δ203: the export catalog, command by command. {@link ExportCatalogDriftTest} proves every command has a decision;
 * this proves each decision is what the exporters do:
 * <ul>
 * <li>every keyword has a sample ({@code export-catalog/samples.txt}), and on every backend an UNSUPPORTED keyword
 * becomes a TODO(gatf-export) line while a MAPPED / STRUCTURAL one exports without one;</li>
 * <li>every PARTIAL decision, per backend, has a sample of the part it leaves out, and that sample shows the
 * emitted TODO or the report note.</li>
 * </ul>
 */
class ExportCatalogAuditTest {

    /** Keywords SelParser folds into another statement: the closer or modifier → the statement that carries it. */
    static final Map<String, String> ABSORBED = Map.of(">>>", "<<<", "]", "[", "end code", "begin code in",
            "#readfile", "readfile", "nowait", "click", "{", "?", "}", "?");

    static Map<String, String> samples() throws Exception {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (String l : Files.readAllLines(Repo.path("alldep-jar/src/test/resources/export-catalog/samples.txt"), StandardCharsets.UTF_8)) {
            if (l.isEmpty() || l.startsWith("# ")) continue;
            int t = l.indexOf('\t');
            assertTrue(t > 0, "samples.txt: no tab in '" + l + "'");
            String k = l.substring(0, t);
            assertTrue(m.put(k, l.substring(t + 1).replace("⏎", "\n")) == null, "samples.txt: duplicate keyword '" + k + "'");
        }
        return m;
    }

    static String script(String keyword, String sample) {
        return (keyword.equals("open") ? "" : "open chrome\n") + "goto http://127.0.0.1/\n" + sample + "\n";
    }

    static SelScript.Step find(List<SelScript.Step> steps, String keyword) {
        for (SelScript.Step s : steps) {
            if (keyword.equals(s.keyword)) return s;
            SelScript.Step c = find(s.children, keyword);
            if (c != null) return c;
        }
        return null;
    }

    static List<ExportResult.Item> at(ExportResult r, int line, Level level) {
        List<ExportResult.Item> out = new ArrayList<ExportResult.Item>();
        for (ExportResult.Item i : r.items) if (i.line == line && i.level == level) out.add(i);
        return out;
    }

    static boolean todoLine(ExportResult r, String statement) {
        String first = statement.trim().split("\\s+")[0];
        for (String l : r.content.split("\n")) if (l.contains("TODO(gatf-export)") && l.contains(first)) return true;
        return false;
    }

    @Test
    void everyCatalogKeywordHasExactlyOneSample() throws Exception {
        Map<String, String> s = samples();
        TreeSet<String> missing = new TreeSet<String>(ExportCatalog.all().keySet());
        missing.removeAll(s.keySet());
        TreeSet<String> stale = new TreeSet<String>(s.keySet());
        stale.removeAll(ExportCatalog.all().keySet());
        assertTrue(missing.isEmpty(), "catalog keywords without a sample in export-catalog/samples.txt: " + missing);
        assertTrue(stale.isEmpty(), "samples for keywords the catalog does not have: " + stale);
    }

    @Test
    void everyDecisionMatchesWhatTheExporterDoes() throws Exception {
        List<String> problems = new ArrayList<String>();
        int checked = 0;
        for (String backend : Exporters.ids()) {
            for (Map.Entry<String, String> e : samples().entrySet()) {
                String k = e.getKey();
                Decision d = ExportCatalog.get(backend, k).decision;
                String src = script(k, e.getValue());
                SelScript.Step s = find(new SelParser().parse("t", src).steps, ABSORBED.getOrDefault(k, k));
                if (s == null) {
                    problems.add(backend + " '" + k + "': the sample has no statement SelParser tags with that keyword");
                    continue;
                }
                if (k.equals("nowait") && !s.noWait) problems.add(backend + " 'nowait': the sample's statement is not marked nowait");
                Decision carried = ABSORBED.containsKey(k) ? ExportCatalog.get(backend, s.keyword).decision : null;
                if (carried != null && carried != d && d != Decision.STRUCTURAL && !k.equals("nowait")) {
                    problems.add(backend + " '" + k + "' is " + d + " but the statement that carries it ('" + s.keyword + "') is " + carried);
                }
                ExportResult r = Exporters.export(backend, "t", src, new ExportOptions());
                List<ExportResult.Item> u = at(r, s.line, Level.UNSUPPORTED);
                String line = src.split("\n")[s.line - 1];
                boolean unsupported = (carried != null ? carried : d) == Decision.UNSUPPORTED;
                if (unsupported && (u.isEmpty() || !todoLine(r, line))) {
                    problems.add(backend + " '" + k + "' is UNSUPPORTED, but '" + line + "' exported without a TODO:\n" + r.report());
                } else if (!unsupported && d != Decision.PARTIAL && !u.isEmpty()) {
                    problems.add(backend + " '" + k + "' is " + d + ", but '" + line + "' exported as TODO: " + u);
                }
                checked++;
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
        assertEquals(ExportCatalog.all().size() * Exporters.ids().size(), checked);
    }

    /** backend → PARTIAL keyword → { a sample of what the mapping leaves out, the expected level, a phrase of its reason }. */
    static final Map<String, Map<String, String[]>> PARTIAL = new LinkedHashMap<String, Map<String, String[]>>();

    private static void p(String backend, String keyword, String sample, Level level, String reason) {
        PARTIAL.computeIfAbsent(backend, b -> new LinkedHashMap<String, String[]>()).put(keyword, new String[] {sample, level.name(), reason});
    }

    static {
        String pw = "playwright", sj = SeleniumJavaExporter.ID;
        p(pw, "chord", "chord \"a\\uE007\" id@q", Level.NOTE, "Selenium Keys (e.g. Keys.ENTER) are not translated");
        p(pw, "actions", "actions movetoelement id@a click", Level.UNSUPPORTED, "action chain other than a single draganddrop");
        p(pw, "clock", "clock pause", Level.UNSUPPORTED, "clock pause has no Playwright equivalent");
        p(pw, "close", "close 2", Level.UNSUPPORTED, "multi-window close");
        p(pw, "emulate", "emulate device \"iPhone 13\"", Level.UNSUPPORTED, "browser-context option");
        p(pw, "maximize", "maximize", Level.NOTE, "set use.viewport in playwright.config");
        p(pw, "open", "open firefox", Level.UNSUPPORTED, "a second browser session");
        p(pw, "screenshot compare", "screenshot compare home 0.2", Level.NOTE, "threshold 0.2 is not mapped");
        p(pw, "state", "state load .auth/a.json", Level.UNSUPPORTED, "storageState is a browser-context option");
        p(pw, "timeout", "timeout 10 20", Level.NOTE, "only the element timeout is exported");
        p(pw, "var", "var v @myplugin x", Level.UNSUPPORTED, "Java expression value");
        p(sj, "actions", "actions movetoelement id@a click", Level.UNSUPPORTED, "action chain other than a single draganddrop");
        p(sj, "close", "close 2", Level.UNSUPPORTED, "multi-window close");
        p(sj, "emulate", "emulate geolocation 1 2", Level.UNSUPPORTED, "geolocation, permissions, colorscheme and offline need CDP");
        p(sj, "open", "open firefox", Level.UNSUPPORTED, "a second browser session");
        p(sj, "timeout", "timeout 10 20", Level.NOTE, "only the element timeout is exported");
        p(sj, "var", "var v @myplugin x", Level.UNSUPPORTED, "Java expression value");
    }

    /** Δ237: one statement per find-expression prefix (line 3 of {@link #script}). */
    static final Map<String, String> PREFIX_SAMPLES = Map.of(
            "eval", "click eval \"a\"==\"a\"",
            "browser-scope", "click browser-scope b2 id@x",
            "session-scope", "click session-scope s2 id@x",
            "relative", "click relative tag@input rightof label@Email");

    @Test
    void everyLocatorPrefixDecisionMatchesWhatTheExporterDoes() {
        List<String> problems = new ArrayList<String>();
        for (String backend : Exporters.ids()) {
            Map<String, ExportCatalog.Entry> prefixes = ExportCatalog.locatorPrefixes(backend);
            assertEquals(new TreeSet<String>(PREFIX_SAMPLES.keySet()), new TreeSet<String>(prefixes.keySet()), backend + ": prefixes without a sample");
            for (ExportCatalog.Entry e : prefixes.values()) {
                String src = script("", PREFIX_SAMPLES.get(e.keyword));
                ExportResult r = Exporters.export(backend, "t", src, new ExportOptions());
                boolean todo = !at(r, 3, Level.UNSUPPORTED).isEmpty() && todoLine(r, PREFIX_SAMPLES.get(e.keyword));
                if (e.decision == Decision.UNSUPPORTED && !todo) problems.add(backend + " prefix '" + e.keyword + "' is UNSUPPORTED but exported:\n" + r.content);
                if (e.decision == Decision.MAPPED && !at(r, 3, Level.UNSUPPORTED).isEmpty()) problems.add(backend + " prefix '" + e.keyword + "' is MAPPED but became a TODO: " + r.report());
            }
        }
        assertEquals(Decision.MAPPED, ExportCatalog.locatorPrefix(SeleniumJavaExporter.ID, "RELATIVE").decision);
        assertEquals(Decision.UNSUPPORTED, ExportCatalog.locatorPrefix("playwright", "relative").decision);
        assertTrue(ExportCatalog.locatorPrefix("playwright", "relative").note.contains("no Playwright equivalent"));
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void everyPartialDecisionHasATestForWhatItLeavesOut() {
        for (String backend : Exporters.ids()) {
            TreeSet<String> partial = new TreeSet<String>();
            for (ExportCatalog.Entry e : ExportCatalog.all(backend).values()) if (e.decision == Decision.PARTIAL) partial.add(e.keyword);
            assertEquals(partial, new TreeSet<String>(PARTIAL.getOrDefault(backend, Map.of()).keySet()),
                    backend + ": the PARTIAL keywords and this test's samples differ; add a sample of what the mapping leaves out");
        }
    }

    @Test
    void everyPartialSampleShowsItsTodoOrNote() {
        List<String> problems = new ArrayList<String>();
        for (Map.Entry<String, Map<String, String[]>> b : PARTIAL.entrySet()) {
            for (Map.Entry<String, String[]> e : b.getValue().entrySet()) {
                String[] v = e.getValue();
                // the open sample is the second open: the first one is part of every script
                ExportResult r = Exporters.export(b.getKey(), "t", script("", v[0]), new ExportOptions());
                Level level = Level.valueOf(v[1]);
                List<ExportResult.Item> items = at(r, 3, level);
                boolean ok = false;
                for (ExportResult.Item i : items) ok |= i.reason.contains(v[2]);
                if (level == Level.UNSUPPORTED) ok &= todoLine(r, v[0]);
                if (!ok) problems.add(b.getKey() + " '" + e.getKey() + "': expected a " + level + " containing '" + v[2] + "' on '" + v[0] + "'\n" + r.report());
            }
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }
}
