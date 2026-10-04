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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ175: per-row trace / report folder names stay valid on Windows and macOS. */
class SafeNamesTest {

    @TempDir
    File tmp;

    @Test
    void safeValuesAreKeptAsIs() {
        assertThat(SafeNames.piece("staging")).isEqualTo("staging");
        assertThat(SafeNames.piece("chrome-headless_2")).isEqualTo("chrome-headless_2");
    }

    @Test
    void windowsAndMacUnsafeCharactersAreReplacedAndHashed() {
        for (String raw : new String[] { "a<b", "a>b", "a:b", "a\"b", "a/b", "a\\b", "a|b", "a?b", "a*b", "a\u0001b", "a.b", "a b", "tr ail. ", "日本" }) {
            String p = SafeNames.piece(raw);
            assertThat(p).matches("[A-Za-z0-9_-]+");
            assertThat(p).as(raw).contains("-");   // the hash suffix marks a changed value
        }
        // two values that clean up the same way stay different
        assertThat(SafeNames.piece("a b")).isNotEqualTo(SafeNames.piece("a/b"));
        assertThat(SafeNames.piece("a b")).isEqualTo(SafeNames.piece("a b"));
    }

    @Test
    void deviceNamesAndLongValuesAreDefused() {
        for (String dev : new String[] { "CON", "con", "Nul", "PRN", "AUX", "COM1", "lpt9" }) {
            String p = SafeNames.piece(dev);
            assertThat(SafeNames.isSafe(p)).as(dev).isTrue();
            assertThat(p.toLowerCase()).isNotEqualTo(dev.toLowerCase());
        }
        String longV = "x".repeat(300);
        assertThat(SafeNames.piece(longV).length()).isLessThanOrEqualTo(SafeNames.MAX + 7);
        assertThat(SafeNames.piece("")).startsWith("x-");
        assertThat(SafeNames.isSafe("CON.chrome")).isFalse();
        assertThat(SafeNames.isSafe("row-con_.chrome")).isTrue();
        assertThat(SafeNames.isSafe("a/b")).isFalse();
        assertThat(SafeNames.isSafe("..")).isFalse();
        assertThat(SafeNames.isSafe(null)).isFalse();
    }

    @Test
    void everyRowDirOfAHostileMatrixIsCreatableAndUnique() throws Exception {
        List<Map<String, String>> data = List.of(Map.of("id", "CON"), Map.of("id", "a:b"), Map.of("id", "a?b"), Map.of("id", " lead"), Map.of("id", "ends."));
        MatrixSpec m = new MatrixSpec();
        m.browsers.addAll(List.of("Chrome 120", "fire/fox"));
        m.data.addAll(data);
        m.idColumn = "id";
        Set<String> dirs = new HashSet<String>();
        for (MatrixRow r : m.expand()) {
            assertThat(SafeNames.isSafe(r.dirName())).as(r.dirName()).isTrue();
            assertThat(r.dirName().length()).isLessThan(120);
            assertThat(dirs.add(r.dirName().toLowerCase())).as("case-insensitive clash (macOS/Windows): " + r.dirName()).isTrue();
            File d = new File(tmp, r.dirName());
            assertThat(d.mkdir()).isTrue();
            Files.writeString(new File(d, "gatf-results.json").toPath(), "{}");
        }
        assertThat(dirs).hasSize(10);
    }
}
