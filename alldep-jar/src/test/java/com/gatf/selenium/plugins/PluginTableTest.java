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
package com.gatf.selenium.plugins;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

import org.junit.jupiter.api.Test;

/** Δ181 (Δ139 carry): plugin name resolution. Built-ins win, every shadowed entry is a warning that names it. */
class PluginTableTest {

    static final List<String> BUILTIN = Arrays.asList(
            "jsonread=com.gatf.selenium.plugins.JsonPlugin@read",
            "api=com.gatf.selenium.plugins.ApiPlugin@api",
            "curl=com.gatf.selenium.plugins.CurlPlugin@execute");

    /** Every class "exists" except acme.Missing. */
    static final BiFunction<String, String, String> SIG = (c, m) -> c.equals("acme.Missing") ? "class not found: " + c : null;

    private static String warnings(PluginTable t) {
        return String.join("\n", t.warnings);
    }

    @Test
    void aPluginsTxtEntryNamedLikeABuiltinIsIgnoredWithAWarningThatNamesIt() {
        PluginTable t = PluginTable.resolve(BUILTIN, Arrays.asList("curl=acme.MyCurl@run", "shout=acme.Shout@execute"), null, SIG);
        assertEquals("com.gatf.selenium.plugins.CurlPlugin@execute", t.table.get("curl"));
        assertEquals("acme.Shout@execute", t.table.get("shout"));
        String w = warnings(t);
        assertTrue(w.contains("plugins.txt: 'curl' (acme.MyCurl@run) has the name of a built-in plugin"), w);
        assertTrue(w.contains("stays the built-in"), w);
    }

    @Test
    void whitespaceOrCaseCannotSlipPastABuiltin() {
        // the old check tested containsKey(name.toLowerCase()) on the untrimmed name, then stored the trimmed one:
        // "curl =x" replaced the built-in curl
        PluginTable t = PluginTable.resolve(BUILTIN, Arrays.asList("curl =acme.Evil@execute", " CURL=acme.Evil2@execute", "Api\t=acme.Evil3@x"), null, SIG);
        assertEquals("com.gatf.selenium.plugins.CurlPlugin@execute", t.table.get("curl"));
        assertEquals("com.gatf.selenium.plugins.ApiPlugin@api", t.table.get("api"));
        assertEquals(3, t.warnings.size(), warnings(t));
        assertTrue(warnings(t).contains("acme.Evil2@execute"), warnings(t));
        assertFalse(t.table.containsKey("curl "));
    }

    @Test
    void anSdkPluginNamedLikeABuiltinIsIgnoredAndTheWarningNamesItsClassAndJar() {
        Map<String, String> v2 = new LinkedHashMap<String, String>();
        v2.put("curl", "acme.Curl in acme-1.0.jar");
        v2.put("greet", "acme.Greet in acme-1.0.jar");
        PluginTable t = PluginTable.resolve(BUILTIN, null, v2, SIG);
        assertEquals("com.gatf.selenium.plugins.CurlPlugin@execute", t.table.get("curl"));
        assertEquals(PluginTable.V2 + "greet", t.table.get("greet"));
        String w = warnings(t);
        assertTrue(w.contains("plugins/: 'curl' (acme.Curl in acme-1.0.jar) has the name of a built-in plugin"), w);
    }

    @Test
    void pluginsTxtBeatsAnSdkPluginOfTheSameNameAndDuplicatesKeepTheFirst() {
        Map<String, String> v2 = new LinkedHashMap<String, String>();
        v2.put("shout", "acme.Shout2 in b.jar");
        PluginTable t = PluginTable.resolve(BUILTIN, Arrays.asList("shout=acme.Shout@execute", "shout=acme.Other@execute"), v2, SIG);
        assertEquals("acme.Shout@execute", t.table.get("shout"));
        assertTrue(t.warnings.isEmpty(), "plain duplicates stay debug-level, as before: " + warnings(t));
        String n = String.join("\n", t.notes);
        assertTrue(n.contains("plugins.txt: 'shout' (acme.Other@execute) is defined twice; keeping the first definition (plugins.txt acme.Shout@execute)"), n);
        assertTrue(n.contains("plugins/: 'shout' (acme.Shout2 in b.jar) is defined twice"), n);
    }

    @Test
    void invalidEntriesAreWarningsAndCommentsBlanksAndBareWordsAreIgnored() {
        PluginTable t = PluginTable.resolve(BUILTIN,
                Arrays.asList("", "   ", "# x=acme.Commented@execute", "noequals", "=acme.NoName@execute", "gone=acme.Missing@execute", "trail=acme.T@"),
                null, SIG);
        assertFalse(t.table.containsKey("x"));
        assertFalse(t.table.containsKey("gone"));
        String w = warnings(t);
        assertTrue(w.contains("invalid plugin entry (empty name)"), w);
        assertTrue(w.contains("invalid plugin 'gone' (gone=acme.Missing@execute): class not found: acme.Missing"), w);
        // "cls@" no longer throws ArrayIndexOutOfBounds: the empty method goes to the signature check
        assertEquals("acme.T@", t.table.get("trail"));
        assertEquals(3, t.builtins.size());
        assertEquals(4, t.table.size(), t.table.toString());
    }

    @Test
    void theTableIsComputedFreshSoRemovedEntriesDisappear() {
        PluginTable before = PluginTable.resolve(BUILTIN, Arrays.asList("shout=acme.Shout@execute"), null, SIG);
        PluginTable after = PluginTable.resolve(BUILTIN, Arrays.asList(), null, SIG);
        assertTrue(before.table.containsKey("shout"));
        assertFalse(after.table.containsKey("shout"));
        assertEquals(Arrays.asList("jsonread", "api", "curl"), Arrays.asList(after.table.keySet().toArray()));
    }

    @Test
    void theShippedBuiltinListResolvesCleanly() {
        PluginTable t = PluginTable.resolve(com.gatf.selenium.PluginCatalog.BUILTIN, null, null, null);
        assertEquals(com.gatf.selenium.PluginCatalog.BUILTIN.size(), t.table.size());
        assertTrue(t.warnings.isEmpty(), warnings(t));
        assertEquals(t.table.keySet(), t.builtins);
    }
}
