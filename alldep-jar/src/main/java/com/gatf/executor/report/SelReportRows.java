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

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Δ163p: how a selenium run's rows read in the PDF / CSV run report, matching the SPA's run summary.
 * <ul>
 * <li>the script row (keyed "-") is the whole script: "(whole script)";</li>
 * <li>a checkpoint ({@code pass "msg"} / warn, keyed "&lt;subtest row&gt; [msg]", or "null [msg]" outside any subtest) is a
 * check of its subtest, not a subtest: "&lt;subtest&gt; › check: msg", SUCCESS or WARNING (a warn does not stop the run);</li>
 * <li>status is SUCCESS / FAILED / UNKNOWN (never reached or skipped), not true / false.</li>
 * </ul>
 */
public final class SelReportRows {

    public static final String SCRIPT_KEY = "-";
    public static final String SCRIPT = "(whole script)";
    public static final String SUCCESS = "SUCCESS", FAILED = "FAILED", UNKNOWN = "UNKNOWN", WARNING = "WARNING";
    /** The message of a subtest that was called but never reached (an earlier step failed). */
    public static final String NOT_REACHED = "Not reached";

    private SelReportRows() {
    }

    /** The row a checkpoint belongs to ("null" for one outside any subtest), or null when the key is not a checkpoint. */
    public static String checkOwner(String key, Collection<String> keys) {
        if (key == null || !key.endsWith("]")) return null;
        // data-driven subtest names may hold brackets themselves: the owner is the longest other row the key extends (scanned from the right)
        for (int i = key.lastIndexOf(" ["); i > 0; i = key.lastIndexOf(" [", i - 1)) {
            String owner = key.substring(0, i);
            // a check's owner is the running subtest's row, "name (n)" (or "(p@i) " data-driven), never a not-run placeholder
            if (owner.equals("null") || (owner.trim().endsWith(")") && keys != null && keys.contains(owner))) return owner;
        }
        return null;
    }

    public static String name(String key, Collection<String> keys) {
        if (key == null) return "";
        if (SCRIPT_KEY.equals(key)) return SCRIPT;
        String owner = checkOwner(key, keys);
        if (owner == null) return key;
        String msg = key.substring(owner.length() + 2, key.length() - 1);
        return (owner.equals("null") ? SCRIPT : owner) + " › check: " + msg;
    }

    /** @param passed null when the row never ran (not reached, or skipped) */
    public static String status(String key, Collection<String> keys, Boolean passed) {
        if (passed == null) return UNKNOWN;
        if (checkOwner(key, keys) != null) return passed ? SUCCESS : WARNING;
        return passed ? SUCCESS : FAILED;
    }

    /** The rows in run order, with each checkpoint moved right after the row it belongs to (the map records it first). */
    public static <V> List<Map.Entry<String, V>> ordered(Map<String, V> rows) {
        List<Map.Entry<String, V>> plain = new ArrayList<>(), out = new ArrayList<>();
        Map<String, List<Map.Entry<String, V>>> checks = new java.util.HashMap<>();
        for (Map.Entry<String, V> e : rows.entrySet()) {
            String owner = checkOwner(e.getKey(), rows.keySet());
            if (owner == null || owner.equals("null")) plain.add(e);
            else checks.computeIfAbsent(owner, k -> new ArrayList<>()).add(e);
        }
        for (Map.Entry<String, V> e : plain) {
            out.add(e);
            addChecks(e.getKey(), checks, out);
        }
        for (List<Map.Entry<String, V>> rest : checks.values()) out.addAll(rest); // owner not a plain row (nested names)
        return out;
    }

    private static <V> void addChecks(String key, Map<String, List<Map.Entry<String, V>>> checks, List<Map.Entry<String, V>> out) {
        List<Map.Entry<String, V>> c = checks.remove(key);
        if (c == null) return;
        for (Map.Entry<String, V> e : c) {
            out.add(e);
            addChecks(e.getKey(), checks, out);
        }
    }
}
