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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/** Q11 — one documented test case (a row of the Test Cases sheet), derived from an API case or a seleasy script. */
public final class TestDoc {

    public String id;              // Δ190: stable TC-xxxxxxxx (from source + name), or TC-0001… with --ids sequential
    public String type;            // API | UI
    public String module;          // folder of the source file ("" at the root)
    public String source;          // test file (relative), as the run reports it
    public String name;            // API case name, or UI subtest name (null = the whole script)
    public String title;
    public String description = "";
    public String priority = "";
    public final Set<String> tags = new LinkedHashSet<String>();
    public final Set<String> requirements = new LinkedHashSet<String>();
    public final List<String> preconditions = new ArrayList<String>();
    public final List<String> steps = new ArrayList<String>();
    public final List<String> expected = new ArrayList<String>();
    /** passed | failed | flaky | skipped | not run */
    public String status = "not run";
    public String error = "";
    /** Δ190: the step number (1-based, 0 = before any step) each {@link #expected} line belongs to. */
    public final List<Integer> expectedStep = new ArrayList<Integer>();
    /** Δ190: an explicit {@code @id:<ID>} tag (wins over the derived ID), else null. */
    public String explicitId;
    /** Δ190: data-provider rows this case repeats over (table mode): the source, its columns and rows. */
    public String dataSource;
    public final List<String> dataColumns = new ArrayList<String>();
    public final List<List<String>> dataRowsTable = new ArrayList<List<String>>();
    /** Δ190: 1-based data row of an expanded case (expand mode, or a Δ175 matrix row), 0 = not expanded. */
    public int dataRow;
    /** Δ190: the expanded row's values ("a=1, b=2"): what its stable ID derives from, so reordering rows keeps IDs. */
    public String dataRowKey = "";
    /** Δ190: the matrix variant (Δ175 profile/browser/data row) an expanded case stands for, "" = none. */
    public String variant = "";
    /** Δ190: last status per run variant (browser, Δ175 profile / data row), for the Run Matrix sheet. */
    public final java.util.Map<String, String> variantStatus = new java.util.LinkedHashMap<String, String>();

    /** Default requirement tags: Jira-style keys ({@code @REQ-12}, {@code @PROJ-401}) or {@code @req:<anything>}. */
    public static final Pattern DEFAULT_REQ = Pattern.compile("@(?:req:(.+)|([A-Z][A-Z0-9_]*-\\d+))");
    private static final Pattern PRIORITY = Pattern.compile("@(?i:p([0-4])|priority[:=]?(\\w+))");

    private static final Pattern EXPLICIT_ID = Pattern.compile("@id:([A-Za-z0-9][A-Za-z0-9_.-]{0,63})");

    /** Adds the @tags found in {@code text}; requirement, priority and (Δ190) {@code @id:} tags are split out. */
    public void addTags(String text, Pattern reqPattern) {
        for (String t : tagsIn(text)) {
            java.util.regex.Matcher x = EXPLICIT_ID.matcher(t);
            if (x.matches()) {
                if (explicitId == null) explicitId = x.group(1);
                continue;
            }
            java.util.regex.Matcher r = reqPattern.matcher(t);
            if (r.matches()) {
                String id = null;
                for (int g = 1; g <= r.groupCount() && id == null; g++) id = r.group(g);
                requirements.add(id == null ? t.substring(1) : id);
                continue;
            }
            java.util.regex.Matcher p = PRIORITY.matcher(t);
            if (p.matches()) {
                priority = p.group(1) != null ? "P" + p.group(1) : p.group(2).toUpperCase(Locale.ROOT);
                continue;
            }
            tags.add(t);
        }
    }

    /** @tags followed by whitespace or the end (so "@call," in prose is not a tag). */
    private static final Pattern TAG = Pattern.compile("(?<!\\S)@[A-Za-z0-9_][A-Za-z0-9_.:-]*(?=\\s|$)");

    static List<String> tagsIn(String text) {
        List<String> out = new ArrayList<String>();
        if (text == null) return out;
        java.util.regex.Matcher m = TAG.matcher(text);
        while (m.find()) out.add(m.group());
        return out;
    }

    static String numbered(List<String> items) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) b.append('\n');
            b.append(i + 1).append(". ").append(items.get(i));
        }
        return b.toString();
    }

    /** The Test Cases sheet header (Δ190: "Test Data" appended, so the earlier columns keep their places). */
    public static final String[] COLUMNS = { "Test Case ID", "Module", "Source", "Title", "Type", "Priority", "Tags",
            "Requirements", "Description", "Preconditions", "Test Steps", "Expected Result", "Last Status", "Last Error", "Test Data" };

    public String[] row() {
        return new String[] { id, module, source, title, type, priority, String.join(" ", tags), String.join(", ", requirements),
                description, numbered(preconditions), numbered(steps), numbered(expected), status, error, dataText() };
    }

    /** Δ190: the data table as text: a header line, then one line per row ({@code a | b}). */
    public String dataText() {
        if (dataColumns.isEmpty()) return "";
        StringBuilder b = new StringBuilder(String.join(" | ", dataColumns));
        for (List<String> r : dataRowsTable) b.append('\n').append(String.join(" | ", r));
        return b.toString();
    }

    /** Δ190: the expected results of step {@code n} (1-based), without their "(step n)" prefix. */
    public List<String> expectedFor(int n) {
        List<String> out = new ArrayList<String>();
        for (int i = 0; i < expected.size(); i++) {
            int at = i < expectedStep.size() ? expectedStep.get(i) : 0;
            if (at == n || (n == 1 && at == 0)) out.add(expected.get(i).replaceFirst("^\\(step \\d+\\) ", ""));
        }
        return out;
    }

    /** Δ190: a copy (for one row of an expanded case). */
    public TestDoc copy() {
        TestDoc d = new TestDoc();
        d.id = id;
        d.type = type;
        d.module = module;
        d.source = source;
        d.name = name;
        d.title = title;
        d.description = description;
        d.priority = priority;
        d.tags.addAll(tags);
        d.requirements.addAll(requirements);
        d.preconditions.addAll(preconditions);
        d.steps.addAll(steps);
        d.expected.addAll(expected);
        d.expectedStep.addAll(expectedStep);
        d.status = status;
        d.error = error;
        d.explicitId = explicitId;
        d.dataSource = dataSource;
        d.dataColumns.addAll(dataColumns);
        for (List<String> r : dataRowsTable) d.dataRowsTable.add(new ArrayList<String>(r));
        d.dataRow = dataRow;
        d.dataRowKey = dataRowKey;
        d.variant = variant;
        return d;
    }
}
