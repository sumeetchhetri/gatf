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
package com.gatf.executor.matrix;

import java.io.File;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.dataprovider.GatfTestDataConfig;
import com.gatf.selenium.SeleniumDriverConfig;

/**
 * Δ175: the child side of a matrix run. {@code gatf test --matrix} starts one {@code gatf test} JVM per row with
 * {@code -Dgatf.matrix.row=<row.json>}; in that JVM this class
 * <ul>
 * <li>keeps only the row's browser in {@code seleniumDriverConfigs} (matched by {@code name}, case-insensitive),</li>
 * <li>sends the run's output to the row's own folder ({@code <out>/matrix/row-<id>}),</li>
 * <li>adds the row's data values and named axis values (Δ218), plus {@code matrixRow} / {@code matrixLabel}, to the global variables (also when the
 *     config reads its test data from {@code testDataConfigFile}).</li>
 * </ul>
 * The profile comes from {@code --env}, which the parent passes. Without the property every method is a no-op, so normal
 * runs, the console and the debugger are unchanged. Values are never logged; only the row id is.
 */
public final class MatrixRowOverlay {

    /** System property naming the row file the parent wrote. */
    public static final String PROPERTY = "gatf.matrix.row";

    private static final ObjectMapper OM = new ObjectMapper();
    private static volatile Row cached;
    private static volatile String cachedFor;

    private MatrixRowOverlay() {}

    /** The row a child JVM runs. */
    public static final class Row {
        public String id, label, profile, browser, dataKey, outBase, outDir;
        public final Map<String, String> data = new LinkedHashMap<String, String>();

        /** The JSON the parent writes for a child. */
        public static ObjectNode toJson(MatrixRow r, File outBase) {
            ObjectNode n = OM.createObjectNode();
            n.put("id", r.id);
            n.put("label", r.label);
            if (r.profile != null) n.put("profile", r.profile);
            if (r.browser != null) n.put("browser", r.browser);
            if (r.dataKey != null) n.put("dataKey", r.dataKey);
            n.put("outBase", outBase.getAbsolutePath());
            n.put("outDir", r.dirName());
            ObjectNode d = n.putObject("data");
            // Δ218: named axis values are row variables too (a spec can't name an axis after a data column)
            for (Map.Entry<String, String> e : r.axes.entrySet()) d.put(e.getKey(), e.getValue());
            for (Map.Entry<String, String> e : r.data.entrySet()) d.put(e.getKey(), e.getValue());
            return n;
        }

        static Row fromJson(JsonNode n) {
            Row r = new Row();
            r.id = text(n, "id");
            r.label = text(n, "label");
            r.profile = text(n, "profile");
            r.browser = text(n, "browser");
            r.dataKey = text(n, "dataKey");
            r.outBase = text(n, "outBase");
            r.outDir = text(n, "outDir");
            if (r.id == null || !SafeNames.isSafe(r.id) || r.outBase == null || r.outDir == null || !SafeNames.isSafe(r.outDir)) {
                throw new IllegalArgumentException("matrix row file is incomplete or has an unsafe id");
            }
            for (Iterator<Map.Entry<String, JsonNode>> it = n.path("data").fields(); it.hasNext();) {
                Map.Entry<String, JsonNode> e = it.next();
                r.data.put(e.getKey(), e.getValue().asText(""));
            }
            return r;
        }

        private static String text(JsonNode n, String k) {
            return n.hasNonNull(k) ? n.get(k).asText() : null;
        }
    }

    /** The row of this JVM, or null when it is not a matrix child. Throws IllegalArgumentException for a bad row file. */
    public static Row active() {
        String p = System.getProperty(PROPERTY);
        if (p == null || p.trim().isEmpty()) return null;
        if (p.equals(cachedFor) && cached != null) return cached;
        try {
            Row r = Row.fromJson(OM.readTree(new File(p.trim())));
            cached = r;
            cachedFor = p;
            return r;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalArgumentException("matrix row file not readable: " + new File(p.trim()).getName());
        }
    }

    /** Test hook: forget the cached row. */
    static void reset() {
        cached = null;
        cachedFor = null;
    }

    /**
     * Called by {@code EnvProfiles.apply} after the profile overlay: the row's browser and out dir. No-op outside a
     * matrix child.
     */
    public static void apply(GatfExecutorConfig c) {
        Row r = active();
        if (r == null || c == null) return;
        apply(c, r);
    }

    static void apply(GatfExecutorConfig c, Row r) {
        if (r.browser != null) {
            List<SeleniumDriverConfig> keep = new ArrayList<SeleniumDriverConfig>();
            List<String> names = new ArrayList<String>();
            if (c.getSeleniumDriverConfigs() != null) {
                for (SeleniumDriverConfig d : c.getSeleniumDriverConfigs()) {
                    if (d == null) continue;
                    names.add(String.valueOf(d.getName()));
                    if (d.getName() != null && d.getName().trim().toLowerCase(Locale.ROOT).equals(r.browser.trim().toLowerCase(Locale.ROOT))) keep.add(d);
                }
            }
            if (keep.isEmpty()) {
                throw new IllegalArgumentException("matrix row " + r.id + ": no seleniumDriverConfigs entry named '" + r.browser + "' (configured: " + String.join(", ", names) + ")");
            }
            c.setSeleniumDriverConfigs(keep.toArray(new SeleniumDriverConfig[0]));
        }
        c.setOutFilesBasePath(r.outBase);
        c.setOutFilesDir(r.outDir);
        withRowData(c, c.getGatfTestDataConfig(), r);
    }

    /**
     * Called by {@code AcceptanceTestContext} once the test data config is known (inline or {@code testDataConfigFile}):
     * the row's values become global variables. Returns the config to use (a new one when there was none). No-op
     * outside a matrix child.
     */
    public static GatfTestDataConfig withRowData(GatfExecutorConfig c, GatfTestDataConfig t) {
        Row r = active();
        return r == null ? t : withRowData(c, t, r);
    }

    static GatfTestDataConfig withRowData(GatfExecutorConfig c, GatfTestDataConfig t, Row r) {
        GatfTestDataConfig out = t != null ? t : new GatfTestDataConfig();
        Map<String, String> g = new LinkedHashMap<String, String>();
        if (out.getGlobalVariables() != null) g.putAll(out.getGlobalVariables());
        g.putAll(r.data);
        g.put("matrixRow", r.id);   // after the data: a column of the same name never hides them
        g.put("matrixLabel", r.label == null ? r.id : r.label);
        out.setGlobalVariables(g);
        if (c != null) c.setGatfTestDataConfig(out);
        return out;
    }
}
