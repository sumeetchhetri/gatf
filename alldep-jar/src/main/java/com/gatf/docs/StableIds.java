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

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Δ190 — stable test-case IDs: derived from what a case is (type, source file, case name, data row / variant), not
 * from its position, so reordering cases or adding new ones never renumbers the others and a re-export never
 * duplicates cases in a test-management tool.
 *
 * <p>{@code TC-} + the first 8 hex digits of SHA-256({@code type|source|name|data row values|variant}). Two cases with
 * the same key (two API cases of one file sharing a name, two equal data rows) get {@code -2}, {@code -3} … in document
 * order. A case's explicit {@code @id:<ID>} tag wins over the derived ID (round-trips from a test-management tool or a
 * skeleton); a second case with the same explicit ID gets {@code -2}, so no two cases ever share an ID.
 */
public final class StableIds {

    private StableIds() {}

    public static void assign(List<TestDoc> docs) {
        Map<String, Integer> seen = new HashMap<String, Integer>();
        Set<String> used = new HashSet<String>();
        for (TestDoc d : docs) {
            String id;
            if (d.explicitId != null) {
                id = d.explicitId + (d.dataRowKey.isEmpty() ? "" : "-R" + hash(d.dataRowKey).substring(0, 6))
                        + (d.variant.isEmpty() ? "" : "-" + hash(d.variant).substring(0, 6));
            } else {
                String key = key(d);
                int n = seen.merge(key, 1, Integer::sum);
                id = "TC-" + hash(key) + (n > 1 ? "-" + n : "");
            }
            // never two cases with one ID: a copied @id: tag, or a derived ID equal to an explicit one, gets -2, -3 …
            String u = id;
            for (int i = 2; !used.add(u); i++) u = id + "-" + i;
            d.id = u;
        }
    }

    /** {@code type|source|name|row|variant}, with the source's separators normalised. */
    static String key(TestDoc d) {
        String src = d.source == null ? "" : d.source.replace('\\', '/').replaceAll("^\\./", "");
        return (d.type == null ? "" : d.type.toUpperCase(Locale.ROOT)) + "|" + src + "|" + (d.name == null ? "" : d.name) + "|"
                + d.dataRowKey + "|" + d.variant;
    }

    static String hash(String key) {
        try {
            byte[] h = MessageDigest.getInstance("SHA-256").digest(key.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < 4; i++) b.append(String.format(Locale.ROOT, "%02X", h[i]));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
