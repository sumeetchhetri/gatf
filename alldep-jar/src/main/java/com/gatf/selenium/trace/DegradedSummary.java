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
package com.gatf.selenium.trace;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Δ221: the {@code degraded} map ({@link ParityMatrix#degraded()}: CDP feature → "method: why") across a distributed
 * run, and its one line for the legacy Velocity summaries. A node's features are merged into the coordinator's under
 * {@code FEATURE@node} keys; the coordinator's own stay bare. The SPA's {@code frontend/src/trace/degraded.ts}
 * ({@code degradedLine}) writes the same line from the same map. Pure: no Selenium types.
 *
 * <p>A node's map is untrusted on the coordinator: only feature-shaped keys ({@code [A-Z][A-Z0-9_]*}) and string
 * values are kept, control characters are dropped, long values are cut, and at most {@link #MAX_PER_NODE} features per
 * node are kept.
 */
public final class DegradedSummary {

    public static final int MAX_PER_NODE = 64;
    static final int MAX_NOTE = 300;
    private static final Pattern FEATURE = Pattern.compile("[A-Z][A-Z0-9_]{0,63}");
    private static final Pattern NODE_UNSAFE = Pattern.compile("[^A-Za-z0-9._:\\-]");

    private DegradedSummary() {
    }

    /** {@code local} (the coordinator's own) plus each node's map under {@code FEATURE@node}, sorted by key. */
    public static Map<String, String> merge(Map<String, String> local, Map<String, ? extends Map<?, ?>> nodes) {
        Map<String, String> out = new TreeMap<>();
        if (local != null) out.putAll(local);
        if (nodes != null) {
            for (Map.Entry<String, ? extends Map<?, ?>> n : nodes.entrySet()) {
                String node = node(n.getKey());
                for (Map.Entry<String, String> e : clean(n.getValue()).entrySet()) out.put(e.getKey() + "@" + node, e.getValue());
            }
        }
        return out;
    }

    /** A node's map as received: feature-shaped keys and string values only (see the class comment). */
    public static Map<String, String> clean(Map<?, ?> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        if (raw == null) return out;
        for (Map.Entry<?, ?> e : new TreeMap<Object, Object>(stringKeys(raw)).entrySet()) {
            if (out.size() >= MAX_PER_NODE) break;
            String k = (String) e.getKey();
            if (!FEATURE.matcher(k).matches() || !(e.getValue() instanceof String)) continue;
            String v = ((String) e.getValue()).replaceAll("\\p{Cntrl}", " ");
            out.put(k, v.length() > MAX_NOTE ? v.substring(0, MAX_NOTE) + "…" : v);
        }
        return out;
    }

    private static Map<Object, Object> stringKeys(Map<?, ?> raw) {
        Map<Object, Object> m = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : raw.entrySet()) if (e.getKey() instanceof String) m.put(e.getKey(), e.getValue());
        return m;
    }

    /** The node's name as a key tag: letters, digits, '.', '_', ':' and '-' (anything else becomes '_'); "node" when blank. */
    static String node(String name) {
        String n = name == null ? "" : NODE_UNSAFE.matcher(name.trim()).replaceAll("_");
        if (n.length() > 64) n = n.substring(0, 64);
        return n.isEmpty() ? "node" : n;
    }

    /**
     * "CDP features off in this run: Trace: CPU profile (Profiler.start: ...); Trace: network (HAR) on node-2 (...)", or
     * null when nothing is degraded. Plain text: escape it for HTML.
     */
    public static String line(Map<String, String> degraded) {
        if (degraded == null || degraded.isEmpty()) return null;
        StringBuilder b = new StringBuilder("CDP features off in this run: ");
        boolean first = true;
        for (Map.Entry<String, String> e : new TreeMap<>(degraded).entrySet()) {
            if (e.getValue() == null) continue;
            String k = e.getKey();
            int at = k.indexOf('@');
            String feature = at < 0 ? k : k.substring(0, at);
            String label = ParityMatrix.LABELS.containsKey(feature) ? ParityMatrix.LABELS.get(feature).replace("`", "") : feature;
            if (!first) b.append("; ");
            first = false;
            b.append(label);
            if (at >= 0) b.append(" on ").append(k.substring(at + 1));
            b.append(" (").append(e.getValue()).append(')');
        }
        return first ? null : b.toString();
    }
}
