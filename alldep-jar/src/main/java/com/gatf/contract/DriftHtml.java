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
package com.gatf.contract;

import java.util.Collections;
import java.util.List;
import java.util.Map;

/**
 * Δ167 — the drift report as one self-contained HTML page (no scripts, no external assets) for CI artifacts; the
 * console's {@code #/drift} view renders the same JSON. Every value is HTML-escaped.
 */
public final class DriftHtml {

    private DriftHtml() {}

    @SuppressWarnings("unchecked")
    public static String render(Map<String, Object> d) {
        Map<String, Object> s = (Map<String, Object>) d.getOrDefault("summary", Collections.emptyMap());
        StringBuilder b = new StringBuilder(8192);
        b.append("<!DOCTYPE html>\n<html lang=\"en\"><head><meta charset=\"utf-8\"><title>OpenAPI drift: ")
                .append(esc(d.get("spec"))).append("</title>\n<style>")
                .append("body{font:14px/1.45 system-ui,sans-serif;margin:24px;color:#1d1d1f}h1{font-size:20px}h2{font-size:16px;margin-top:28px}")
                .append("table{border-collapse:collapse;width:100%}td,th{border-bottom:1px solid #ddd;padding:4px 8px;text-align:left;vertical-align:top}")
                .append("code{font:12px ui-monospace,monospace}.tiles{display:flex;gap:12px;flex-wrap:wrap}.tile{border:1px solid #ddd;border-radius:6px;padding:8px 14px}")
                .append(".n{font-size:20px;font-weight:600}.bad{color:#b3261e}.ok{color:#1e7d32}.muted{color:#666}")
                .append("</style></head><body>\n");
        b.append("<h1>OpenAPI drift <span class=\"muted\">").append(esc(d.get("title"))).append("</span></h1>\n");
        b.append("<p class=\"muted\">Spec <code>").append(esc(d.get("spec"))).append("</code> (").append(esc(d.get("specVersion")))
                .append("), base paths <code>").append(esc(join((List<Object>) d.get("bases")))).append("</code>. ")
                .append(Boolean.TRUE.equals(d.get("drift")) ? "<b class=\"bad\">Drift found.</b>" : "<b class=\"ok\">No drift.</b>").append("</p>\n");
        b.append("<div class=\"tiles\">");
        tile(b, "operations", s.get("operations"), false);
        tile(b, "tested", s.get("tested"), false);
        tile(b, "untested", s.get("untested"), true);
        tile(b, "undocumented", s.get("undocumented"), true);
        tile(b, "shape drift", s.get("shapeDrift"), true);
        tile(b, "requests", s.get("observations"), false);
        b.append("</div>\n");

        b.append("<h2>Untested operations</h2>\n");
        List<Map<String, Object>> un = (List<Map<String, Object>>) d.getOrDefault("untested", Collections.emptyList());
        if (un.isEmpty()) b.append("<p class=\"muted\">Every operation was exercised.</p>\n");
        else {
            b.append("<table><tr><th>Operation</th><th>Method</th><th>Path</th></tr>\n");
            for (Map<String, Object> r : un) b.append("<tr><td>").append(esc(r.get("operation"))).append("</td><td><code>").append(esc(r.get("method")))
                    .append("</code></td><td><code>").append(esc(r.get("path"))).append("</code></td></tr>\n");
            b.append("</table>\n");
        }

        b.append("<h2>Undocumented endpoints</h2>\n");
        List<Map<String, Object>> ud = (List<Map<String, Object>>) d.getOrDefault("undocumented", Collections.emptyList());
        if (ud.isEmpty()) b.append("<p class=\"muted\">No request fell outside the spec.</p>\n");
        else {
            b.append("<table><tr><th>Method</th><th>Path</th><th>Why</th><th>Requests</th><th>Statuses</th><th>Samples</th></tr>\n");
            for (Map<String, Object> r : ud) b.append("<tr><td><code>").append(esc(r.get("method"))).append("</code></td><td><code>").append(esc(r.get("path")))
                    .append("</code></td><td>").append(esc(r.get("reason"))).append("</td><td>").append(esc(r.get("count"))).append("</td><td>")
                    .append(esc(join((List<Object>) r.get("statuses")))).append("</td><td><code>")
                    .append(esc(join((List<Object>) r.get("samples"))).replace(", ", "<br>")).append("</code></td></tr>\n");
            b.append("</table>\n");
        }

        b.append("<h2>Response shape drift</h2>\n");
        List<Map<String, Object>> sh = (List<Map<String, Object>>) d.getOrDefault("shapes", Collections.emptyList());
        if (sh.isEmpty()) b.append("<p class=\"muted\">Every checked response matched its schema.</p>\n");
        else {
            b.append("<table><tr><th>Operation</th><th>Failing / checked</th><th>Differences (count)</th></tr>\n");
            for (Map<String, Object> r : sh) {
                b.append("<tr><td>").append(esc(r.get("operation"))).append("</td><td>").append(esc(r.get("failing"))).append(" / ").append(esc(r.get("checked")))
                        .append("</td><td>");
                for (Map<String, Object> f : (List<Map<String, Object>>) r.getOrDefault("failures", Collections.emptyList()))
                    b.append("<code>").append(esc(f.get("message"))).append("</code> (").append(esc(f.get("count"))).append(")<br>");
                if (r.get("moreFailures") != null) b.append("<span class=\"muted\">+").append(esc(r.get("moreFailures"))).append(" more</span><br>");
                for (Object n : (List<Object>) r.getOrDefault("notes", Collections.emptyList()))
                    b.append("<span class=\"muted\">note: ").append(esc(n)).append("</span><br>");
                b.append("</td></tr>\n");
            }
            b.append("</table>\n");
        }
        b.append("<p class=\"muted\">").append(esc(s.get("matched"))).append(" requests matched an operation, ")
                .append(esc(s.get("outOfScope"))).append(" were outside the spec's base paths or not API calls; ")
                .append(esc(s.get("checked"))).append(" responses checked against the schema.</p>\n");
        b.append("</body></html>\n");
        return b.toString();
    }

    private static void tile(StringBuilder b, String label, Object n, boolean badWhenNonZero) {
        boolean bad = badWhenNonZero && n instanceof Number && ((Number) n).intValue() > 0;
        b.append("<div class=\"tile\"><div class=\"n").append(bad ? " bad" : "").append("\">").append(esc(n)).append("</div><div class=\"muted\">")
                .append(esc(label)).append("</div></div>");
    }

    private static String join(List<Object> l) {
        if (l == null) return "";
        StringBuilder b = new StringBuilder();
        for (Object o : l) { if (b.length() > 0) b.append(", "); b.append(o); }
        return b.toString();
    }

    static String esc(Object o) {
        String s = o == null ? "" : String.valueOf(o);
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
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
