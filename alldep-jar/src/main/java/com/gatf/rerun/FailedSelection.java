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
package com.gatf.rerun;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ235: {@code gatf test --last-failed}: which tests of an earlier run's report to run again. Reads a
 * {@code gatf-results.json} or a {@code gatf-junit.xml} (both written by the CLI reporter) and keeps:
 * <ul>
 *  <li>every test whose final status is failed ({@code failed}, {@code timedOut}, a JUnit {@code <failure>} /
 *      {@code <error>}). A flaky test passed on a retry and is not selected; a skipped one did not fail.</li>
 *  <li>with {@link Mode#WARNED} ({@code --last-failed=warned}), also the tests that passed with a {@code warn}
 *      checkpoint: status {@code warned} (Δ234), or {@code degraded} in reports written before the rename.</li>
 * </ul>
 * API cases are selected by file + name, UI scripts by their configured path ({@link #focusPatterns()}, exact
 * patterns for {@link com.gatf.executor.core.TestFilter}). A UI row that names a subtest also records that subtest, so
 * {@link RerunScope} can run only the failed subtests of a script that supports it. Pure: no run state.
 */
public final class FailedSelection {

    /** What {@code --last-failed[=failed|warned]} re-runs. */
    public enum Mode {
        FAILED, WARNED;

        /** {@code null}, "" or "failed" → FAILED; "warned" → WARNED; anything else is a usage error. */
        public static Mode of(String v) {
            String s = v == null ? "" : v.trim().toLowerCase(Locale.ROOT);
            if (s.isEmpty() || s.equals("failed") || s.equals("true")) return FAILED;
            if (s.equals("warned")) return WARNED;
            throw new IllegalArgumentException("--last-failed takes failed or warned, got '" + v + "'");
        }
    }

    /** One test of the report. {@code subtest} is the UI row's subtest without the {@code [browser]} prefix, or null. */
    public static final class Item {
        public final boolean ui;
        public final String suite, name, status, subtest;

        Item(String suite, String name, String status) {
            this.suite = suite == null ? "" : suite.replace('\\', '/');
            this.name = name == null ? "" : name;
            this.status = status;
            this.ui = this.suite.toLowerCase(Locale.ROOT).endsWith(".sel");
            this.subtest = ui ? subtestOf(this.name) : null;
        }

        /** The report title: {@code <file> › <name>} (API) or {@code [browser] › <script> › <subtest>} (UI). */
        public String title() {
            if (!ui) return suite + " › " + name;
            Matcher m = BROWSER.matcher(name);
            String b = m.find() ? m.group(1) : "";
            return "[" + b + "] › " + suite + (subtest == null ? "" : " › " + subtest);
        }

        @Override public String toString() { return title() + " (" + status + ")"; }
    }

    static final Pattern BROWSER = Pattern.compile("^\\[([^\\]]*)\\]\\s?");

    /** "[chrome] login (1)" → "login (1)"; "[chrome]" (the whole script) → null. */
    static String subtestOf(String name) {
        Matcher m = BROWSER.matcher(name);
        String rest = m.find() ? name.substring(m.end()) : name;
        rest = rest.trim();
        return rest.isEmpty() || rest.equals("-") ? null : rest;
    }

    public final String source;
    public final String format;
    public final Mode mode;
    /** Tests in the report. */
    public final int total;
    /** The selected tests, in report order. */
    public final List<Item> items;
    /** UI rows that did not run (skipped / not reached) in a script that has a selected row: a subtest re-run runs them too. */
    public final List<Item> notRun;

    private FailedSelection(String source, String format, Mode mode, int total, List<Item> items, List<Item> notRun) {
        this.source = source;
        this.format = format;
        this.mode = mode;
        this.total = total;
        this.items = Collections.unmodifiableList(items);
        this.notRun = Collections.unmodifiableList(notRun);
    }

    /**
     * Reads {@code report}: JUnit XML when it ends in {@code .xml} or starts with {@code <}, else results JSON.
     * @throws NoSuchFileException when it does not exist
     * @throws IllegalArgumentException when it is not a GATF results JSON / JUnit XML
     */
    public static FailedSelection read(Path report, Mode mode) throws IOException {
        if (report == null || !Files.isRegularFile(report)) throw new NoSuchFileException(String.valueOf(report));
        byte[] b = Files.readAllBytes(report);
        String text = new String(b, StandardCharsets.UTF_8);
        String src = report.toString().replace('\\', '/');
        String t = text.trim();
        if (t.startsWith("﻿")) t = t.substring(1).trim();
        if (report.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xml") || t.startsWith("<")) return fromJunit(t, src, mode);
        JsonNode root;
        try {
            root = new ObjectMapper().readTree(t);
        } catch (com.fasterxml.jackson.core.JsonProcessingException e) {
            throw new IllegalArgumentException(src + " is not a GATF results JSON: " + e.getOriginalMessage());
        }
        return fromJson(root, src, mode);
    }

    /** From a {@code gatf-results.json} tree. */
    public static FailedSelection fromJson(JsonNode root, String source, Mode mode) {
        if (root == null || !root.isObject() || !root.path("tests").isArray()) {
            throw new IllegalArgumentException(source + " is not a GATF results JSON (no \"tests\" array)");
        }
        List<Item> all = new ArrayList<Item>();
        for (JsonNode t : root.path("tests")) {
            all.add(new Item(t.path("suite").asText(""), t.path("name").asText(""), norm(t.path("status").asText(""))));
        }
        return select(all, source, "json", mode);
    }

    /** From a {@code gatf-junit.xml} (or any Surefire-style JUnit XML). DOCTYPEs are refused (no external entities). */
    public static FailedSelection fromJunit(String xml, String source, Mode mode) {
        Document d;
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setExpandEntityReferences(false);
            f.setXIncludeAware(false);
            d = f.newDocumentBuilder().parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalArgumentException(source + " is not a readable JUnit XML: " + e.getMessage());
        }
        String rootName = d.getDocumentElement().getTagName();
        if (!rootName.equals("testsuites") && !rootName.equals("testsuite")) {
            throw new IllegalArgumentException(source + " is not a JUnit XML (root <" + rootName + ">)");
        }
        List<Item> all = new ArrayList<Item>();
        NodeList cases = d.getElementsByTagName("testcase");
        for (int i = 0; i < cases.getLength(); i++) {
            Element tc = (Element) cases.item(i);
            String suite = tc.getAttribute("classname");
            if (suite.isEmpty() && tc.getParentNode() instanceof Element) suite = ((Element) tc.getParentNode()).getAttribute("name");
            all.add(new Item(suite, tc.getAttribute("name"), junitStatus(tc)));
        }
        return select(all, source, "junit", mode);
    }

    /** passed / failed / warned / skipped / flaky for one {@code <testcase>}. */
    static String junitStatus(Element tc) {
        String prop = null;
        boolean failure = false, warnFailure = false, skipped = false, flaky = false;
        for (Node n = tc.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (!(n instanceof Element)) continue;
            Element e = (Element) n;
            switch (e.getTagName()) {
                case "failure": case "error": {
                    String type = e.getAttribute("type").toLowerCase(Locale.ROOT);
                    if (type.equals("degraded") || type.equals("warned")) warnFailure = true;
                    else failure = true;
                    break;
                }
                case "skipped": skipped = true; break;
                case "flakyFailure": case "flakyError": case "rerunFailure": case "rerunError": flaky = true; break;
                case "properties": {
                    NodeList ps = e.getElementsByTagName("property");
                    for (int i = 0; i < ps.getLength(); i++) {
                        Element p = (Element) ps.item(i);
                        if ("gatf.status".equals(p.getAttribute("name"))) prop = p.getAttribute("value");
                    }
                    break;
                }
                default: break;
            }
        }
        if (failure) return "failed";
        if (warnFailure) return "warned";
        if (prop != null && !prop.isEmpty()) return norm(prop);
        if (skipped) return "skipped";
        return flaky ? "flaky" : "passed";
    }

    /** Status spellings across report versions: {@code degraded} (6.0 before Δ234) reads as {@code warned}. */
    static String norm(String status) {
        String s = status == null ? "" : status.trim();
        if (s.equalsIgnoreCase("degraded") || s.equalsIgnoreCase("warned")) return "warned";
        if (s.equalsIgnoreCase("timedout") || s.equalsIgnoreCase("timeout")) return "timedOut";
        return s.toLowerCase(Locale.ROOT);
    }

    static boolean selected(String status, Mode mode) {
        if (status.equals("failed") || status.equals("timedOut") || status.equals("error") || status.equals("interrupted")) return true;
        return mode == Mode.WARNED && status.equals("warned");
    }

    private static FailedSelection select(List<Item> all, String source, String format, Mode mode) {
        List<Item> items = new ArrayList<Item>();
        Set<String> seen = new LinkedHashSet<String>();
        Set<String> uiSuites = new LinkedHashSet<String>();
        for (Item it : all) {
            if (!selected(it.status, mode)) continue;
            if (!seen.add(it.suite + '\u0000' + it.name)) continue;   // a merged shard report may list a test twice
            items.add(it);
            if (it.ui) uiSuites.add(it.suite);
        }
        List<Item> notRun = new ArrayList<Item>();
        for (Item it : all) {
            if (it.ui && it.status.equals("skipped") && it.subtest != null && uiSuites.contains(it.suite)) notRun.add(it);
        }
        return new FailedSelection(source, format, mode, all.size(), items, notRun);
    }

    public boolean isEmpty() { return items.isEmpty(); }

    /** UI scripts with a selected row, in report order. */
    public List<String> scripts() {
        Set<String> out = new LinkedHashSet<String>();
        for (Item it : items) if (it.ui) out.add(it.suite);
        return new ArrayList<String>(out);
    }

    /** API case files with a selected case, in report order. */
    public List<String> apiFiles() {
        Set<String> out = new LinkedHashSet<String>();
        for (Item it : items) if (!it.ui) out.add(it.suite);
        return new ArrayList<String>(out);
    }

    public int apiCount() {
        int n = 0;
        for (Item it : items) if (!it.ui) n++;
        return n;
    }

    /**
     * Per UI script: the subtest rows to run again (selected rows plus the rows that did not run), or an empty set
     * when the whole script must re-run. Every script also reports a whole-script row ({@code [browser]}, no subtest)
     * that fails with its failing subtest; it means "whole script" only when no subtest row of the script is selected
     * (the failure was outside any subtest).
     */
    public Map<String, Set<String>> subtestRows() {
        Map<String, Set<String>> out = new LinkedHashMap<String, Set<String>>();
        Set<String> scriptRow = new LinkedHashSet<String>();
        for (Item it : items) {
            if (!it.ui) continue;
            out.computeIfAbsent(it.suite, k -> new LinkedHashSet<String>());
            if (it.subtest == null) scriptRow.add(it.suite);
            else out.get(it.suite).add(it.subtest);
        }
        for (String s : scriptRow) if (out.get(s).isEmpty()) out.put(s, null);   // marker: whole script
        for (Item it : notRun) {
            Set<String> rows = out.get(it.suite);
            if (rows != null) rows.add(it.subtest);
        }
        for (Map.Entry<String, Set<String>> e : out.entrySet()) if (e.getValue() == null) e.setValue(new LinkedHashSet<String>());
        return out;
    }

    /**
     * Exact {@code --focus} patterns for {@link com.gatf.executor.core.TestFilter}: an API case's title is
     * {@code <file> › <name>} plus any {@code @tags} of its description; a UI script's is its configured path plus its
     * header {@code @tags}. An API file's path separators match {@code /} or {@code \} (its title keeps the OS
     * separator; UI titles are normalised to {@code /}).
     */
    public List<String> focusPatterns() {
        Set<String> out = new LinkedHashSet<String>();
        for (Item it : items) {
            if (it.ui) out.add("^" + Pattern.quote(it.suite) + "(?:$| @)");
            else out.add("^" + anySep(it.suite) + Pattern.quote(" › " + it.name) + "(?:$|(?: @\\S+)+$)");
        }
        return new ArrayList<String>(out);
    }

    /** {@code a/b.xml} → a pattern matching {@code a/b.xml} and {@code a\b.xml}. */
    static String anySep(String path) {
        StringBuilder b = new StringBuilder();
        String[] parts = path.split("/", -1);
        for (int i = 0; i < parts.length; i++) {
            if (i > 0) b.append("[\\\\/]");
            if (!parts[i].isEmpty()) b.append(Pattern.quote(parts[i]));
        }
        return b.toString();
    }

    /**
     * The number of tests to run again: each API case, and per UI script and browser its selected subtest rows, or 1
     * when only its whole-script row is selected (a failing subtest also fails its script's row: counted once).
     */
    public int count() {
        int n = apiCount();
        Map<String, Integer> subs = new LinkedHashMap<String, Integer>();
        for (Item it : items) {
            if (!it.ui) continue;
            String key = it.suite + '\u0000' + browserOf(it.name);
            subs.merge(key, it.subtest == null ? 0 : 1, Integer::sum);
        }
        for (int c : subs.values()) n += Math.max(1, c);
        return n;
    }

    static String browserOf(String name) {
        Matcher m = BROWSER.matcher(name);
        return m.find() ? m.group(1) : "";
    }

    /** "2 failed tests (1 API case, 1 UI script) from out/gatf-results.json". */
    public String describe() {
        int api = apiCount();
        int ui = scripts().size();
        int n = count();
        String what = mode == Mode.WARNED ? "failed or warned" : "failed";
        StringBuilder b = new StringBuilder().append(n).append(' ').append(what).append(n == 1 ? " test" : " tests");
        List<String> parts = new ArrayList<String>();
        if (api > 0) parts.add(api + (api == 1 ? " API case" : " API cases"));
        if (ui > 0) parts.add(ui + (ui == 1 ? " UI script" : " UI scripts"));
        if (!parts.isEmpty()) b.append(" (").append(String.join(", ", parts)).append(')');
        return b.append(" from ").append(source).toString();
    }
}
