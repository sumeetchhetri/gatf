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

import java.util.List;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ190 — the traceability matrices outside the xlsx: {@code gatf-traceability.json} (read by the console's
 * Traceability view through {@code /misc?action=testdocs&format=json}) and {@code gatf-traceability.html}, a
 * self-contained page (no scripts, no external assets) for a CI artifact or the run's report folder. Pure.
 */
public final class TraceView {

    private TraceView() {}

    public static ObjectNode json(TestDocsGenerator.Model m) {
        ObjectMapper om = new ObjectMapper();
        ObjectNode root = om.createObjectNode();
        root.put("schema", "gatf-traceability/1");
        root.put("statusApplied", m.statusApplied);
        ObjectNode sum = root.putObject("summary");
        int covered = 0, passing = 0, failing = 0;
        for (String[] r : m.matrix) {
            if (!r[8].equals("Not covered")) covered++;
            if (r[8].equals("Passing")) passing++;
            if (r[8].equals("Failing")) failing++;
        }
        sum.put("requirements", m.reqs.size());
        sum.put("covered", covered);
        sum.put("coveragePct", m.reqs.isEmpty() ? 0.0 : Math.round(1000.0 * covered / m.reqs.size()) / 10.0);
        sum.put("passing", passing);
        sum.put("failing", failing);
        sum.put("testCases", m.docs.size());
        sum.put("unlinked", m.unlinked.size());
        ArrayNode tcs = root.putArray("testCases");
        for (TestDoc d : m.docs) {
            ObjectNode t = tcs.addObject();
            t.put("id", d.id);
            t.put("title", d.title);
            t.put("type", d.type);
            t.put("module", d.module == null ? "" : d.module);
            t.put("source", d.source == null ? "" : d.source);
            t.put("priority", d.priority);
            t.put("status", d.status);
            ArrayNode rq = t.putArray("requirements");
            for (String r : d.requirements) rq.add(r);
            ArrayNode tg = t.putArray("tags");
            for (String g : d.tags) tg.add(g);
            if (!d.variantStatus.isEmpty()) {
                ObjectNode v = t.putObject("variants");
                for (java.util.Map.Entry<String, String> e : d.variantStatus.entrySet()) v.put(e.getKey(), e.getValue());
            }
        }
        ArrayNode reqs = root.putArray("requirements");
        for (String[] r : m.matrix) {
            ObjectNode q = reqs.addObject();
            q.put("id", r[0]);
            q.put("title", r[1]);
            q.put("module", r[2]);
            ArrayNode ids = q.putArray("tests");
            for (String id : r[3].split(",\\s*")) if (!id.isEmpty()) ids.add(id);
            q.put("passed", Integer.parseInt(r[5]));
            q.put("failed", Integer.parseInt(r[6]));
            q.put("notRun", Integer.parseInt(r[7]));
            q.put("status", r[8]);
            q.put("note", r[9]);
        }
        ArrayNode un = root.putArray("unlinked");
        for (String[] r : m.unlinked) un.add(r[0]);
        ArrayNode vs = root.putArray("variants");
        for (String v : Traceability.variants(m.docs)) vs.add(v);
        return root;
    }

    public static String html(TestDocsGenerator.Model m) {
        StringBuilder b = new StringBuilder();
        b.append("<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">")
                .append("<title>GATF traceability</title><style>")
                .append("body{font:14px/1.45 system-ui,-apple-system,Segoe UI,sans-serif;margin:24px;color:#1d2433;background:#fff}")
                .append("h1{font-size:20px;margin:0 0 4px}h2{font-size:16px;margin:28px 0 8px}p.sub{color:#5b6475;margin:0 0 16px}")
                .append(".tiles{display:flex;gap:12px;flex-wrap:wrap}.tile{border:1px solid #dde2ea;border-radius:8px;padding:10px 14px;min-width:120px}")
                .append(".tile b{display:block;font-size:20px}.tile span{color:#5b6475;font-size:12px}")
                .append("table{border-collapse:collapse;width:100%;margin-top:6px}th,td{border-bottom:1px solid #e7eaf0;padding:6px 8px;text-align:left;vertical-align:top}")
                .append("th{background:#f5f7fa;font-weight:600}td.n{text-align:right}")
                .append(".s{border-radius:10px;padding:1px 8px;font-size:12px;white-space:nowrap}.Passing,.passed{background:#e3f5e8;color:#17663a}")
                .append(".Failing,.failed{background:#fde7e7;color:#a12020}.flaky,.Partially{background:#fff3d6;color:#7a5600}")
                .append(".Not,.skipped,.notrun{background:#eef0f4;color:#4b5363}")
                .append("@media (prefers-color-scheme:dark){body{background:#14171c;color:#e4e7ec}th{background:#1d2128}th,td{border-color:#2a2f38}.tile{border-color:#2a2f38}p.sub,.tile span{color:#9aa3b2}}")
                .append("</style></head><body>");
        ObjectNode j = json(m);
        ObjectNode s = (ObjectNode) j.get("summary");
        b.append("<h1>Traceability</h1><p class=\"sub\">").append(m.statusApplied ? "Status from the last run." : "No run results: every test is not run.")
                .append("</p><div class=\"tiles\">");
        tile(b, s.get("requirements").asText(), "requirements");
        tile(b, s.get("covered").asText() + " (" + s.get("coveragePct").asText() + "%)", "covered by tests");
        tile(b, s.get("passing").asText(), "passing");
        tile(b, s.get("failing").asText(), "failing");
        tile(b, s.get("testCases").asText(), "test cases");
        tile(b, s.get("unlinked").asText(), "with no requirement");
        b.append("</div>");

        b.append("<h2>Requirement × test × last result</h2><table><thead><tr>");
        for (String h : new String[] { "Requirement", "Title", "Tests", "Passed", "Failed", "Not run", "Status" }) b.append("<th>").append(h).append("</th>");
        b.append("</tr></thead><tbody>");
        for (String[] r : m.matrix) {
            b.append("<tr><td>").append(esc(r[0])).append("</td><td>").append(esc(r[1])).append(r[9].isEmpty() ? "" : " <em>(" + esc(r[9]) + ")</em>")
                    .append("</td><td>").append(esc(r[3])).append("</td><td class=\"n\">").append(r[5]).append("</td><td class=\"n\">").append(r[6])
                    .append("</td><td class=\"n\">").append(r[7]).append("</td><td>").append(badge(r[8])).append("</td></tr>");
        }
        b.append("</tbody></table>");

        b.append("<h2>Tests with no requirement</h2>");
        if (m.unlinked.isEmpty()) b.append("<p>None: every test case is linked to a requirement.</p>");
        else table(b, Traceability.UNLINKED_COLUMNS, m.unlinked, 5);

        List<String> vs = Traceability.variants(m.docs);
        if (!vs.isEmpty()) {
            b.append("<h2>Test × run variant</h2>");
            table(b, m.runMatrix.get(0), m.runMatrix.subList(1, m.runMatrix.size()), -2);
        }

        b.append("<h2>Coverage</h2>");
        table(b, m.coverage.get(0), m.coverage.subList(1, m.coverage.size()), -1);
        b.append("</body></html>\n");
        return b.toString();
    }

    private static void tile(StringBuilder b, String v, String label) {
        b.append("<div class=\"tile\"><b>").append(esc(v)).append("</b><span>").append(esc(label)).append("</span></div>");
    }

    /** {@code badgeCol}: that column is a status (-2: every column after the second; -1: none). */
    private static void table(StringBuilder b, String[] head, List<String[]> rows, int badgeCol) {
        b.append("<table><thead><tr>");
        for (String h : head) b.append("<th>").append(esc(h)).append("</th>");
        b.append("</tr></thead><tbody>");
        for (String[] r : rows) {
            b.append("<tr>");
            for (int i = 0; i < r.length; i++) {
                boolean badge = badgeCol == i || (badgeCol == -2 && i >= 2);
                b.append("<td>").append(badge ? badge(r[i]) : esc(r[i])).append("</td>");
            }
            b.append("</tr>");
        }
        b.append("</tbody></table>");
    }

    private static String badge(String status) {
        if (status == null || status.isEmpty()) return "";
        String cls = status.split(" ")[0].replace("not", "notrun");
        if (status.equals("not run")) cls = "notrun";
        return "<span class=\"s " + esc(cls) + "\">" + esc(status) + "</span>";
    }

    static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (char c : s.toCharArray()) {
            switch (c) {
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '&': b.append("&amp;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c);
            }
        }
        return b.toString();
    }
}
