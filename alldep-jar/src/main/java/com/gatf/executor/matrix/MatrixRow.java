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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ175: one row of a data-matrix run: a profile, a browser, named axis values (Δ218) and a data row (each optional,
 * at least one set).
 *
 * <p>{@link #id} is the row's <b>stable id</b>, the {@code matrixRow} field of every test record in {@code gatf-results.json}:
 * its pieces ({@link SafeNames#piece}) joined with {@code .}, in axis order profile, browser, named axes, data
 * ({@code staging.chrome.r2}, {@code prod.firefox.alice}). It depends on the row's values, never on its position in the
 * expansion, so it is the same on every machine and in every shard, and it is a valid file name on Windows and macOS.
 * {@link #label} is the human form that {@code gatf docs} shows as the run variant ({@code staging/chrome/row 2}).
 */
public final class MatrixRow {

    /** Position in the expanded matrix (0-based); for display order only, never part of the id. */
    public final int index;
    public final String profile, browser;
    /** The data row's key: its {@code idColumn} value, else its 1-based number; null = no data axis. */
    public final String dataKey;
    /** The data row's values (column → value), in column order; empty without a data axis. */
    public final Map<String, String> data;
    /** Δ218: the named axes' values (axis name → value), in spec order; empty without named axes. */
    public final Map<String, String> axes;
    public final String id, label;

    public MatrixRow(int index, String profile, String browser, String dataKey, Map<String, String> data) {
        this(index, profile, browser, dataKey, data, dataKey != null && dataKey.trim().matches("[0-9]+"));
    }

    /** {@code numbered}: the data key is the row's number (id piece {@code r<N>}), not an {@code idColumn} value. */
    public MatrixRow(int index, String profile, String browser, String dataKey, Map<String, String> data, boolean numbered) {
        this(index, profile, browser, null, dataKey, data, numbered);
    }

    /**
     * Δ218: with named axes ({@code axes}: axis name → this row's value, in spec order). Each adds the id piece
     * {@code <name>-<value>} and the label piece {@code name=value}, between the browser and the data row.
     */
    public MatrixRow(int index, String profile, String browser, Map<String, String> axes, String dataKey, Map<String, String> data, boolean numbered) {
        this.index = index;
        this.profile = blank(profile) ? null : profile.trim();
        this.browser = blank(browser) ? null : browser.trim();
        this.dataKey = blank(dataKey) ? null : dataKey.trim();
        this.data = Collections.unmodifiableMap(new LinkedHashMap<String, String>(data == null ? Collections.<String, String>emptyMap() : data));
        this.axes = Collections.unmodifiableMap(new LinkedHashMap<String, String>(axes == null ? Collections.<String, String>emptyMap() : axes));
        if (this.profile == null && this.browser == null && this.dataKey == null && this.axes.isEmpty()) throw new IllegalArgumentException("a matrix row needs a profile, a browser or a data row");
        List<String> ids = new ArrayList<String>(), labels = new ArrayList<String>();
        if (this.profile != null) { ids.add(SafeNames.piece(this.profile)); labels.add(this.profile); }
        if (this.browser != null) { ids.add(SafeNames.piece(this.browser)); labels.add(this.browser); }
        for (Map.Entry<String, String> e : this.axes.entrySet()) {
            ids.add(SafeNames.piece(e.getKey() + "-" + e.getValue()));
            labels.add(e.getKey() + "=" + e.getValue());
        }
        if (this.dataKey != null) {
            ids.add(numbered ? "r" + this.dataKey : SafeNames.piece(this.dataKey));
            labels.add("row " + this.dataKey);
        }
        this.id = String.join(".", ids);
        this.label = printable(String.join("/", labels));
    }

    /** The row's own folder under the matrix dir: {@code row-<id>}. */
    public String dirName() { return "row-" + id; }

    /**
     * Every code point that is a control character (terminal escapes), invalid in XML 1.0 (U+FFFE, U+FFFF, lone
     * surrogates) or a bidi / invisible format character (U+202E…) becomes {@code ?}.
     */
    static String printable(String s) {
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length();) {
            int cp = s.codePointAt(i);
            int n = Character.charCount(cp);
            boolean lone = n == 1 && Character.isSurrogate(s.charAt(i));
            boolean xmlOk = cp == 0x9 || cp == 0xA || cp == 0xD || (cp >= 0x20 && cp <= 0xD7FF) || (cp >= 0xE000 && cp <= 0xFFFD) || (cp >= 0x10000 && cp <= 0x10FFFF);
            boolean bad = lone || !xmlOk || Character.isISOControl(cp) || Character.getType(cp) == Character.FORMAT;
            if (bad) b.append('?');
            else b.appendCodePoint(cp);
            i += n;
        }
        return b.toString();
    }

    private static boolean blank(String s) { return s == null || s.trim().isEmpty(); }

    @Override
    public String toString() { return id; }
}
