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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ204: the parsed-spec cache is bounded and still serves an unchanged file from memory. */
class SpecDocCacheTest {

    @TempDir Path dir;

    static String spec(int i) {
        return "{\"openapi\":\"3.0.0\",\"info\":{\"title\":\"t" + i + "\",\"version\":\"1\"},\"paths\":{}}";
    }

    @Test
    void manyDistinctSpecsStayWithinTheBound() throws Exception {
        for (int i = 0; i < SpecDoc.CACHE_MAX * 3; i++) {
            Path p = dir.resolve("s" + i + ".json");
            Files.writeString(p, spec(i));
            SpecDoc.load(p.toFile());
        }
        assertTrue(SpecDoc.cacheSize() <= SpecDoc.CACHE_MAX, "cache holds " + SpecDoc.cacheSize());
    }

    @Test
    void anUnchangedFileIsServedFromTheCacheAndAChangedOneIsReparsed() throws Exception {
        Path p = dir.resolve("same.json");
        Files.writeString(p, spec(1));
        File f = p.toFile();
        SpecDoc a = SpecDoc.load(f);
        assertSame(a, SpecDoc.load(f));
        Files.writeString(p, spec(2));
        assertTrue(f.setLastModified(f.lastModified() + 5000));
        SpecDoc b = SpecDoc.load(f);
        assertNotSame(a, b);
        assertEquals("t2", b.root.path("info").path("title").asText());
    }

    @Test
    void theMostRecentlyUsedSpecSurvivesEviction() throws Exception {
        Path hot = dir.resolve("hot.json");
        Files.writeString(hot, spec(0));
        SpecDoc first = SpecDoc.load(hot.toFile());
        for (int i = 0; i < SpecDoc.CACHE_MAX * 2; i++) {
            Path p = dir.resolve("c" + i + ".json");
            Files.writeString(p, spec(i));
            SpecDoc.load(p.toFile());
            assertSame(first, SpecDoc.load(hot.toFile()));   // touched on every round: never the eldest
        }
    }
}
