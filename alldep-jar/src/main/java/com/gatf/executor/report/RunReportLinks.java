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
package com.gatf.executor.report;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Δ243a: the links a console run ({@code PUT /reports?action=playTest}) returns, on success and on failure, so the UI
 * opens this run's report as soon as the run ends: {@code report} (the script's own result page) and
 * {@code reportIndex} (the run's selenium-index page), each {@code /reports/<run dir>/<page>.html}. The page's data is
 * the same path with {@code .data.json}. Pure.
 */
public final class RunReportLinks {

    private RunReportLinks() {
    }

    /** {@code /reports/<rel>} with '/' separators and no leading slash doubled; null for a blank or unsafe path. */
    public static String url(String rel) {
        if (rel == null || rel.trim().isEmpty()) return null;
        String r = rel.replace('\\', '/');
        while (r.startsWith("/")) r = r.substring(1);
        for (String seg : r.split("/")) {
            if (seg.isEmpty() || seg.equals(".") || seg.equals("..") || seg.indexOf(':') >= 0 || seg.indexOf('%') >= 0) return null;
        }
        return "/reports/" + r;
    }

    /** {@code {report?, reportIndex?}} for the run's pages (out-dir relative paths); empty when neither is known. */
    public static Map<String, Object> of(String page, String index) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        String p = url(page), i = url(index);
        if (p != null) m.put("report", p);
        if (i != null) m.put("reportIndex", i);
        return m;
    }
}
