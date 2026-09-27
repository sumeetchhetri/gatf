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

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ190 — documented test cases → the import files of test-management tools, one step per row with its expected result:
 * <ul>
 * <li>{@code testrail}: TestRail CSV import, template "Test Case (Steps)", row layout "Test cases use multiple rows"
 * (a new case starts at a non-empty Title);</li>
 * <li>{@code xray-csv}: Xray Test Case Importer CSV, {@code ;}-delimited, rows grouped by Issue Id, Test Type
 * {@code Manual};</li>
 * <li>{@code xray-json}: Xray test bulk-import JSON ({@code testtype}, {@code fields}, {@code steps[action, data, result]},
 * {@code xray_test_repository_folder}, {@code update_key});</li>
 * <li>{@code zephyr}: Zephyr Scale CSV import (Name, Objective, Precondition, Folder, Priority, Labels, Coverage,
 * Test Script (Steps) - Step / - Expected Result); Name only on a case's first row. Its import documents no key
 * column, so a re-import creates cases: the GATF ID label is what matches them up;</li>
 * <li>{@code azure}: Azure Test Plans CSV import (ID, Work Item Type = Test Case, Title, Test Step, Step Action,
 * Step Expected, Assigned To, State = Design, Priority; Area Path when given); ID, Work Item Type and Title on every row.</li>
 * </ul>
 * Each case carries GATF's stable ID (a label / custom column), and a map from GATF IDs to the tool's own IDs fills the
 * tool's update column (TestRail ID, Xray Issue Key / update_key, Azure ID), so re-importing updates the cases
 * instead of duplicating them. Preconditions go to the tool's
 * precondition field, or (Azure, which has none) become the first steps.
 */
public final class ToolExports {

    public static final List<String> TOOLS = Arrays.asList("testrail", "xray-csv", "xray-json", "zephyr", "azure");

    /** Export options. */
    public static final class Options {
        /** GATF ID → the tool's ID (TestRail C123, Jira key, Azure work item id): fills the tool's update column. */
        public Map<String, String> toolIds = new LinkedHashMap<String, String>();
        /** Azure Test Plans Area Path (must exist in the project); empty = no Area Path column. */
        public String azureAreaPath = "";
    }

    public static final String[] TESTRAIL = { "ID", "Title", "Section", "Template", "Type", "Priority", "Preconditions", "References",
            "Steps (Step)", "Steps (Expected Result)", "GATF ID" };
    public static final String[] XRAY = { "Issue Id", "Issue Key", "Test Type", "Summary", "Priority", "Labels", "Description",
            "Test Repository Folder", "Requirements", "Action", "Data", "Result" };
    public static final String[] ZEPHYR = { "Name", "Objective", "Precondition", "Folder", "Priority", "Labels", "Coverage",
            "Test Script (Steps) - Step", "Test Script (Steps) - Expected Result" };
    public static final String[] AZURE = { "ID", "Work Item Type", "Title", "Test Step", "Step Action", "Step Expected", "Assigned To",
            "State", "Priority" };

    private ToolExports() {}

    /** Writes the named tool's file into {@code dir}; returns its path. */
    public static Path write(String tool, List<TestDoc> docs, Path dir, Options o) throws IOException {
        switch (tool) {
            case "testrail": {
                Path f = dir.resolve("gatf-testrail.csv");
                Sheets.writeCsv(f, TESTRAIL, testrail(docs, o));
                return f;
            }
            case "xray-csv": {
                Path f = dir.resolve("gatf-xray.csv");
                Sheets.writeCsv(f, XRAY, xray(docs, o), ';');
                return f;
            }
            case "xray-json": {
                Path f = dir.resolve("gatf-xray.json");
                ObjectMapper om = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
                Files.write(f, om.writeValueAsString(xrayJson(docs, o, om)).getBytes(StandardCharsets.UTF_8));
                return f;
            }
            case "zephyr": {
                Path f = dir.resolve("gatf-zephyr-scale.csv");
                Sheets.writeCsv(f, ZEPHYR, zephyr(docs, o));
                return f;
            }
            case "azure": {
                Path f = dir.resolve("gatf-azure-test-plans.csv");
                List<String[]> rows = azure(docs, o);
                Sheets.writeCsv(f, azureHeader(o), rows);
                return f;
            }
            default:
                throw new IllegalArgumentException("unknown export '" + tool + "' (one of " + String.join(", ", TOOLS) + ")");
        }
    }

    /** {@code testrail,xray-csv} / {@code all} → the tools, validated. */
    public static List<String> parse(String spec) {
        Set<String> out = new LinkedHashSet<String>();
        for (String t : spec.split(",")) {
            String k = t.trim().toLowerCase(Locale.ROOT);
            if (k.isEmpty()) continue;
            if (k.equals("all")) out.addAll(TOOLS);
            else if (k.equals("xray")) { out.add("xray-csv"); out.add("xray-json"); }
            else if (TOOLS.contains(k)) out.add(k);
            else throw new IllegalArgumentException("--export: unknown tool '" + t.trim() + "' (testrail, xray-csv, xray-json, zephyr, azure, all)");
        }
        return new ArrayList<String>(out);
    }

    // ---------------------------------------------------------------------------------------------- per tool

    static List<String[]> testrail(List<TestDoc> docs, Options o) {
        List<String[]> rows = new ArrayList<String[]>();
        for (TestDoc d : docs) {
            List<String[]> st = steps(d, false);
            for (int i = 0; i < st.size(); i++) {
                boolean first = i == 0;
                rows.add(new String[] { first ? tool(o, d) : "", first ? d.title : "", first ? folder(d, " > ") : "", first ? "Test Case (Steps)" : "",
                        first ? "Automated" : "", first ? testrailPriority(d.priority) : "", first ? TestDoc.numbered(d.preconditions) : "",
                        first ? String.join(", ", d.requirements) : "", st.get(i)[0], st.get(i)[1], first ? d.id : "" });
            }
        }
        return rows;
    }

    static List<String[]> xray(List<TestDoc> docs, Options o) {
        List<String[]> rows = new ArrayList<String[]>();
        int n = 0;
        for (TestDoc d : docs) {
            n++;
            List<String[]> st = steps(d, false);
            for (int i = 0; i < st.size(); i++) {
                boolean first = i == 0;
                rows.add(new String[] { String.valueOf(n), first ? tool(o, d) : "", "Manual", first ? d.title : "", first ? jiraPriority(d.priority) : "",
                        first ? labels(d, ",") : "", first ? description(d) : "", first ? folder(d, "/") : "", first ? String.join(",", d.requirements) : "",
                        st.get(i)[0], st.get(i)[2], st.get(i)[1] });
            }
        }
        return rows;
    }

    static ArrayNode xrayJson(List<TestDoc> docs, Options o, ObjectMapper om) {
        ArrayNode a = om.createArrayNode();
        for (TestDoc d : docs) {
            ObjectNode t = a.addObject();
            t.put("testtype", "Manual");
            ObjectNode f = t.putObject("fields");
            f.put("summary", d.title);
            f.put("description", description(d));
            ArrayNode l = f.putArray("labels");
            for (String x : labelList(d)) l.add(x);
            if (!jiraPriority(d.priority).isEmpty()) f.putObject("priority").put("name", jiraPriority(d.priority));
            String folder = folder(d, "/");
            if (!folder.isEmpty()) t.put("xray_test_repository_folder", folder);
            String key = o.toolIds.get(d.id);
            if (key != null && !key.isEmpty()) t.put("update_key", key);
            ArrayNode steps = t.putArray("steps");
            for (String[] s : steps(d, false)) {
                ObjectNode sn = steps.addObject();
                sn.put("action", s[0]);
                sn.put("data", s[2]);
                sn.put("result", s[1]);
            }
        }
        return a;
    }

    static List<String[]> zephyr(List<TestDoc> docs, Options o) {
        List<String[]> rows = new ArrayList<String[]>();
        for (TestDoc d : docs) {
            List<String[]> st = steps(d, false);
            for (int i = 0; i < st.size(); i++) {
                boolean first = i == 0;
                rows.add(new String[] { first ? d.title : "", first ? description(d) : "", first ? TestDoc.numbered(d.preconditions) : "",
                        first ? "/" + folder(d, "/") : "", first ? zephyrPriority(d.priority) : "", first ? labels(d, ",") : "",
                        first ? String.join(",", d.requirements) : "", st.get(i)[0], st.get(i)[1] });
            }
        }
        return rows;
    }

    static String[] azureHeader(Options o) {
        if (o.azureAreaPath == null || o.azureAreaPath.isEmpty()) return AZURE;
        String[] h = Arrays.copyOf(AZURE, AZURE.length + 1);
        h[AZURE.length] = "Area Path";
        return h;
    }

    static List<String[]> azure(List<TestDoc> docs, Options o) {
        boolean area = o.azureAreaPath != null && !o.azureAreaPath.isEmpty();
        List<String[]> rows = new ArrayList<String[]>();
        for (TestDoc d : docs) {
            List<String[]> st = steps(d, true);
            for (int i = 0; i < st.size(); i++) {
                String[] r = { tool(o, d), "Test Case", d.title, String.valueOf(i + 1), st.get(i)[0], st.get(i)[1], "", "Design", azurePriority(d.priority) };
                if (area) {
                    r = Arrays.copyOf(r, r.length + 1);
                    r[r.length - 1] = o.azureAreaPath;
                }
                rows.add(r);
            }
        }
        return rows;
    }

    // ---------------------------------------------------------------------------------------------- helpers

    /** {action, expected, data} per step; at least one row (a case with no steps still gets its title row). */
    static List<String[]> steps(TestDoc d, boolean preconditionsAsSteps) {
        List<String[]> out = new ArrayList<String[]>();
        if (preconditionsAsSteps) for (String p : d.preconditions) out.add(new String[] { "Precondition: " + p, "", "" });
        String data = d.dataText();
        for (int i = 0; i < d.steps.size(); i++) {
            out.add(new String[] { d.steps.get(i), String.join("\n", d.expectedFor(i + 1)), i == 0 ? data : "" });
        }
        if (d.steps.isEmpty()) {
            List<String> exp = d.expectedFor(1);
            out.add(new String[] { exp.isEmpty() ? "" : "Check", String.join("\n", exp), data });
        }
        return out;
    }

    private static String tool(Options o, TestDoc d) {
        String t = o.toolIds.get(d.id);
        return t == null ? "" : t;
    }

    private static String folder(TestDoc d, String sep) {
        String m = d.module == null ? "" : d.module.replace('\\', '/');
        return sep.equals("/") ? m : m.replace("/", sep);
    }

    private static List<String> labelList(TestDoc d) {
        List<String> l = new ArrayList<String>();
        l.add("gatf-" + d.id);
        for (String t : d.tags) l.add(t.startsWith("@") ? t.substring(1) : t);
        return l;
    }

    private static String labels(TestDoc d, String sep) {
        return String.join(sep, labelList(d));
    }

    private static String description(TestDoc d) {
        StringBuilder b = new StringBuilder(d.description == null ? "" : d.description);
        b.append(b.length() == 0 ? "" : "\n").append("GATF ").append(d.id).append(" (").append(d.source == null ? "" : d.source)
                .append(d.name == null ? "" : " / " + d.name).append(')');
        if (!d.requirements.isEmpty()) b.append("\nRequirements: ").append(String.join(", ", d.requirements));
        return b.toString();
    }

    static String testrailPriority(String p) {
        switch (p == null ? "" : p) {
            case "P0": return "Critical";
            case "P1": return "High";
            case "P2": return "Medium";
            case "P3": case "P4": return "Low";
            default: return "";
        }
    }

    static String jiraPriority(String p) {
        switch (p == null ? "" : p) {
            case "P0": return "Highest";
            case "P1": return "High";
            case "P2": return "Medium";
            case "P3": return "Low";
            case "P4": return "Lowest";
            default: return "";
        }
    }

    static String zephyrPriority(String p) {
        switch (p == null ? "" : p) {
            case "P0": case "P1": return "High";
            case "P2": return "Normal";
            case "P3": case "P4": return "Low";
            default: return "";
        }
    }

    static String azurePriority(String p) {
        switch (p == null ? "" : p) {
            case "P0": case "P1": return "1";
            case "P2": return "2";
            case "P3": return "3";
            case "P4": return "4";
            default: return "";
        }
    }

    /** A {@code gatf_id,tool_id} csv (a header row is skipped) → map. */
    public static Map<String, String> readIdMap(Path file) throws Exception {
        Map<String, String> m = new LinkedHashMap<String, String>();
        List<String[]> rows = file.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".xlsx") ? Sheets.readXlsx(file) : Sheets.readCsv(file);
        for (int i = 0; i < rows.size(); i++) {
            String[] r = rows.get(i);
            if (r.length < 2 || r[0].isBlank()) continue;
            if (i == 0 && r[0].trim().toLowerCase(Locale.ROOT).replace(' ', '_').matches("gatf_?id|test_case_id|id")) continue;
            m.put(r[0].trim(), r[1].trim());
        }
        return m;
    }
}
