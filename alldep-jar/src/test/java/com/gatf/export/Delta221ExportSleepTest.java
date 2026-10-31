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
package com.gatf.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.gatf.export.SelScript.Kind;
import com.gatf.export.SelScript.Step;

/**
 * Δ221: the exporters follow Δ207's `sleep`: a ${name} / $v{name} argument exports (evaluated when the step runs), and
 * a literal is any whole number of milliseconds within long range (the 12-digit cap is gone).
 */
class Delta221ExportSleepTest {

    static Step one(String line) {
        return SelParserTest.one(line);
    }

    static String export(String backend, String body) {
        ExportResult r = Exporters.export(backend, "t", "open chrome\ngoto http://127.0.0.1/\n" + body + "\n", new ExportOptions());
        return r.content;
    }

    @Test
    void parserAcceptsAVariableAndAnyLongLiteral() {
        Step v = one("sleep ${delay}");
        assertEquals(Kind.SLEEP, v.kind);
        assertEquals("${delay}", v.text);
        assertEquals("true", v.args.get("expr"));
        Step w = one("sleep $v{d}");
        assertEquals(Kind.SLEEP, w.kind);
        assertEquals("$v{d}", w.text);
        Step big = one("sleep 1234567890123");   // 13 digits: refused before (\d{1,12})
        assertEquals(Kind.SLEEP, big.kind);
        assertNull(big.args.get("expr"));
        assertEquals(Kind.SLEEP, one("sleep " + Long.MAX_VALUE).kind);
        assertEquals(Kind.SLEEP, one("sleep \"250\"").kind);   // quoted, as SleepCommand reads it
        assertEquals("250", one("sleep \"250\"").text);
    }

    @Test
    void whatTheRealParserRefusesStaysUnsupported() {
        for (String bad : new String[] { "sleep x", "sleep 1e3", "sleep -1", "sleep 9223372036854775808", "sleep $p{prov.0.x}" }) {
            Step s = one(bad);
            assertEquals(Kind.UNSUPPORTED, s.kind, bad);
            assertEquals("sleep", s.keyword, bad);
        }
        assertTrue(one("sleep $p{prov.0.x}").reason.contains("provider"));
    }

    @Test
    void playwrightWaitsForTheNumber() {
        String ts = export("playwright", "sleep ${delay}\nsleep $v{d}\nsleep 1234567890123");
        assertTrue(ts.contains("await page.waitForTimeout(sleepMs(env('GATF_DELAY')));"), ts);
        assertTrue(ts.contains("await page.waitForTimeout(sleepMs(vars['d']));"), ts);
        assertTrue(ts.contains("function sleepMs(value: string): number {"), ts);
        // a JS timer holds at most 2^31-1 ms: a longer literal is capped, with a note
        assertTrue(ts.contains("await page.waitForTimeout(2147483647);"), ts);
        assertFalse(ts.contains("1234567890123);"), ts);
        assertFalse(ts.contains("TODO(gatf-export): sleep"), ts);
    }

    @Test
    void seleniumJavaPausesForTheParsedLong() {
        String java = export("selenium-java", "sleep ${delay}\nsleep 1234567890123");
        assertTrue(java.contains("pause(Long.parseLong((env(\"GATF_DELAY\")).trim()));"), java);
        assertTrue(java.contains("pause(1234567890123L);"), java);
        assertTrue(java.contains("private static void pause(long ms)"), java);
        assertFalse(java.contains("TODO(gatf-export): sleep"), java);
    }
}
