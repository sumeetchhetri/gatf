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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ175 (the Δ190a hook): the matrix rows of a {@code gatf test --matrix} run, read back from its merged
 * {@code gatf-results.json}. A record of a matrix run carries {@code matrixRow} (the row's stable id) plus
 * {@code profile} / {@code browser} / {@code row}; its variant is what {@link TestDocsGenerator#variant} makes of
 * those ({@code staging/chrome/row 2}), so the expanded cases and the run's status always line up.
 *
 * <p>A case's variants are the variants of the records of its source file (a matrix run runs every case in every
 * row), in the order the run reported them. Records without {@code matrixRow} (a normal run) give no variants.
 */
public final class MatrixRunRows implements DataRows.MatrixRows {

    private final Map<String, Set<String>> bySuite = new LinkedHashMap<String, Set<String>>();

    private MatrixRunRows() {}

    /** The rows of {@code results}, or {@link DataRows.MatrixRows#NONE} when it is not a matrix run (or unreadable). */
    public static DataRows.MatrixRows fromResults(Path results) {
        try {
            return of(new ObjectMapper().readTree(results.toFile()));
        } catch (Exception e) {
            return NONE;
        }
    }

    static DataRows.MatrixRows of(JsonNode root) {
        MatrixRunRows m = new MatrixRunRows();
        for (JsonNode t : root.path("tests")) {
            if (!t.hasNonNull("matrixRow")) continue;
            String v = TestDocsGenerator.variant(t);
            if (v == null || v.isEmpty()) continue;
            m.bySuite.computeIfAbsent(t.path("suite").asText(""), k -> new LinkedHashSet<String>()).add(v);
        }
        return m.bySuite.isEmpty() ? NONE : m;
    }

    @Override
    public List<String> variants(TestDoc doc) {
        if (doc == null || doc.source == null) return null;
        Set<String> out = new LinkedHashSet<String>();
        for (Map.Entry<String, Set<String>> e : bySuite.entrySet()) {
            if (Traceability.sameFile(doc.source, e.getKey())) out.addAll(e.getValue());
        }
        return out.isEmpty() ? null : new ArrayList<String>(out);
    }
}
