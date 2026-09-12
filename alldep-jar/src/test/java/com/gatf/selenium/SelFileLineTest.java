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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** Δ163p: Sumeet's Windows runner showed "L0 D: Fail:…": __set__cln__ split "<file>:<line>" at the drive colon. */
class SelFileLineTest {

    @Test
    void theLineIsAfterTheLastColon() {
        assertArrayEquals(new Object[] { "D:\\proj\\tests\\5thMarch\\Ip_clinical.sel", 42 }, SelFileLine.parse("D:\\proj\\tests\\5thMarch\\Ip_clinical.sel:42"));
        assertArrayEquals(new Object[] { "C:/x/y.sel", 7 }, SelFileLine.parse("C:/x/y.sel:7"));
        assertArrayEquals(new Object[] { "/p/tests/a.sel", 3 }, SelFileLine.parse("/p/tests/a.sel:3"));
        assertArrayEquals(new Object[] { "a.sel", 1 }, SelFileLine.parse("a.sel:1"));
        assertNull(SelFileLine.parse("D:\\proj\\a.sel"));   // no line: the old split threw and was swallowed
        assertNull(SelFileLine.parse("a.sel:"));
        assertNull(SelFileLine.parse("a.sel:x1"));
        assertNull(SelFileLine.parse(":3"));
        assertNull(SelFileLine.parse(null));
    }

    @Test
    void relativeNamesWorkWithWindowsPaths() {
        assertEquals("5thMarch/Ip_clinical.sel", SelFileLine.relative("D:\\proj\\tests\\5thMarch\\Ip_clinical.sel", "D:\\proj\\tests"));
        assertEquals("5thMarch/Ip_clinical.sel", SelFileLine.relative("d:\\proj\\tests\\5thMarch\\Ip_clinical.sel", "D:/proj/tests/"));
        assertEquals("ui/a.sel", SelFileLine.relative("/tmp/p/tests/ui/a.sel", "/tmp/p/tests"));
        assertEquals("/tmp/p/testsX/a.sel", SelFileLine.relative("/tmp/p/testsX/a.sel", "/tmp/p/tests"));   // a sibling, not under base
        assertEquals("E:/other/a.sel", SelFileLine.relative("E:\\other\\a.sel", "D:\\proj\\tests"));
        assertEquals("a.sel", SelFileLine.relative("a.sel", null));
        assertNull(SelFileLine.relative(null, "x"));
        assertEquals("t/a.sel", SelFileLine.relative("\\\\SRV\\share\\proj\\t\\a.sel", "\\\\srv\\share\\proj"));   // UNC, any case
    }
}
