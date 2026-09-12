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
package com.gatf.ai.heal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ163p: the healer finds the failing step from the runtime's REAL failure message, which quotes the locator value
 * ("Element not found by selector id@'place-order' at line number 3"); Δ150's tests used an unquoted synthetic message,
 * so "Heal last failure" answered "no line ... matches the recorded failure" on every real run.
 */
class Delta163pHealTest {

    private static HealRun.Script script(Path dir, String body) throws Exception {
        Path f = dir.resolve("checkout.sel");
        Files.write(f, body.getBytes(StandardCharsets.UTF_8));
        return HealRun.readScript(f, "checkout.sel");
    }

    @Test
    void theRuntimeFailureMessageNamesItsStep(@TempDir Path dir) throws Exception {
        HealRun.Script s = script(dir, "open chrome\ngoto file:///x/heal-page.html\nclick id@place-order\n??5 css@\"#done\"\n");
        TraceFailure f = TraceFailure.of("Element not found by selector id@'place-order' at line number 3 ", null, null);
        HealRun.Step st = HealRun.resolveStep(s, null, f);
        assertEquals(3, st.line);
        assertEquals("recorded-failure", st.source);
        // a double-quoted value in the script, single-quoted in the message
        s = script(dir, "open chrome\n??5 css@\"#done\" click\n");
        assertEquals(2, HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector css@'#done' at line number 2", null, null)).line);
    }

    @Test
    void theNamedLineSettlesALocatorUsedTwice(@TempDir Path dir) throws Exception {
        HealRun.Script s = script(dir, "open chrome\nclick id@go\ngoto about:blank\nclick id@go\n");
        assertEquals(4, HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector id@'go' at line number 4", null, null)).line);
        // no line number: still ambiguous, still asks (never guessed)
        assertThrows(HealRun.BadInput.class, () -> HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector id@'go'", null, null)));
        // a line number that is not one of the matching lines does not pick a line on its own
        assertThrows(HealRun.BadInput.class, () -> HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector id@'go' at line number 3", null, null)));
    }

    @Test
    void aValueWithInnerQuotesResolvesThroughTheNamedLine(@TempDir Path dir) throws Exception {
        // blind verifier: the runtime writes xpath@'//a[text()='Log in']' raw; unquoting cuts it at the inner quote
        HealRun.Script s = script(dir, "open chrome\ngoto about:blank\nclick xpath@\"//a[text()='Log in']\"\n??3 css@\"input[name='q']\" click\n");
        assertEquals(3, HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector xpath@'//a[text()='Log in']' at line number 3", null, null)).line);
        assertEquals(4, HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector css@'input[name='q']' at line number 4", null, null)).line);
        // the named line must carry the failing value: a stray line number never picks a line on its own
        assertThrows(HealRun.BadInput.class, () -> HealRun.resolveStep(s, null, TraceFailure.of("Element not found by selector css@'other' at line number 4", null, null)));
        assertEquals("//a[text()='x']", HealRun.locatorValue("xpath@\"//a[text()='x']\""));
        // second verifier round: a short value that merely occurs in the failure text ("in" in "input", "line") never wins
        HealRun.Script s2 = script(dir, "open chrome\ngoto about:blank\nclick id@\"in\"\n");
        assertThrows(HealRun.BadInput.class, () -> HealRun.resolveStep(s2, null, TraceFailure.of("Element not found by selector css@'input[name='q']' at line number 3", null, null)));
        // same value, different kind: not the failing locator either
        HealRun.Script s3 = script(dir, "open chrome\ngoto about:blank\nclick css@\"input[name='q']\"\n");
        assertThrows(HealRun.BadInput.class, () -> HealRun.resolveStep(s3, null, TraceFailure.of("Element not found by selector xpath@'input[name='q']' at line number 3", null, null)));
    }

    @Test
    void unquotingKeepsWholeTokenRules() {
        assertEquals("by selector id@place-order at", HealRun.unquoteLocators("by selector id@'place-order' at"));
        assertEquals("css@h1 and css@#done", HealRun.unquoteLocators("css@\"h1\" and css@'#done'"));
        assertEquals(false, HealRun.containsToken(HealRun.unquoteLocators("selector id@'place-order-btn'"), "id@place-order"));
    }
}
