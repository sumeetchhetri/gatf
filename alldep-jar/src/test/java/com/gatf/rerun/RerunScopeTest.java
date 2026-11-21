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
package com.gatf.rerun;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ235: which subtests a --last-failed re-run calls. */
class RerunScopeTest {

    static final List<String> HOOKED = Arrays.asList(
            "// @shop",
            "open chrome",
            "beforeEach",
            "{",
            "    goto https://shop.test/",
            "}",
            "func \"fill\"",
            "{",
            "    type 'a' id@'q'",
            "}",
            "subtest \"search\"",
            "{",
            "    @call \"fill\"",
            "}",
            "only subtest \"cart\"",
            "{",
            "    click id@'cart'",
            "}",
            "skip subtest \"cart and pay\"",
            "{",
            "}",
            "// subtest \"commented\"",
            "/* subtest \"blocked\"",
            "*/",
            "subtest \"say \\\"hi\\\"\"",
            "{",
            "}",
            "@call \"search\"",
            "@call \"cart\"");

    static final List<String> PLAIN = Arrays.asList("open chrome", "subtest \"a\"", "{", "}", "subtest \"b\"", "{", "}", "@call \"a\"", "@call \"b\"");

    @AfterEach
    void reset() {
        RerunScope.clear();
    }

    static Set<String> set(String... s) {
        return new LinkedHashSet<String>(Arrays.asList(s));
    }

    @Test
    void declaredSubtestsSkipCommentsAndKeepMarkersAndQuotes() {
        assertEquals(set("search", "cart", "cart and pay", "say \"hi\""), RerunScope.declaredSubtests(HOOKED));
        // unquoted names, and [tag] parts that SubTestCommand strips from the name
        assertEquals(set("login", "checkout", "pay"), RerunScope.declaredSubtests(Arrays.asList(
                "subtest login", "{", "}", "subtest \"checkout[smoke]\"", "skip subtest pay[slow] {", "}")));
    }

    @Test
    void baseNamePicksTheLongestDeclaredPrefix() {
        Set<String> d = set("cart", "cart and pay", "a");
        assertEquals("cart", RerunScope.baseName("cart (1)", d));
        assertEquals("cart and pay", RerunScope.baseName("cart and pay (2) (sku:9)", d));
        assertEquals("cart", RerunScope.baseName("cart", d));                 // a call that was never reached
        assertEquals("cart", RerunScope.baseName("cart (1) (p@3) ", d));      // data-driven row
        assertNull(RerunScope.baseName("carts (1)", d));
        assertNull(RerunScope.baseName("beforeEach", d));
        assertNull(RerunScope.baseName(null, d));
    }

    @Test
    void perSubtestContextsMakeAScriptSupportIt() {
        RerunScope.Plan p = RerunScope.plan(HOOKED, set("cart (1)"), true);
        assertNotNull(p);
        assertEquals(set("cart"), p.keep);
        assertTrue(p.narrows());
        assertEquals(set("a"), RerunScope.plan(PLAIN, set("a (1)"), true).keep);
    }

    @Test
    void sharedContextsOrTheOptOutRunTheWholeScript() {
        assertNull(RerunScope.plan(HOOKED, set("cart (1)"), false), "a beforeEach alone does not prove independence");
        assertNull(RerunScope.plan(PLAIN, set("a (1)"), false));
        System.setProperty("gatf.lastFailed.subtests", "false");
        try {
            assertNull(RerunScope.plan(PLAIN, set("a (1)"), true));
        } finally {
            System.clearProperty("gatf.lastFailed.subtests");
        }
    }

    @Test
    void theWholeScriptRunsWhenItCannotBeNarrowedSafely() {
        assertNull(RerunScope.plan(HOOKED, Collections.<String>emptySet(), true), "the failure was outside any subtest");
        assertNull(RerunScope.plan(HOOKED, set("imported thing (1)"), true), "a row this file does not declare");
        assertNull(RerunScope.plan(HOOKED, set("search (1)", "cart (1)", "cart and pay", "say \"hi\" (1)"), true), "every subtest selected anyway");
        assertNull(RerunScope.plan(null, set("cart (1)"), true), "unreadable script");
        assertNull(RerunScope.plan(Arrays.asList("open chrome", "goto https://x.test/"), set("x (1)"), true), "no subtests");
    }

    @Test
    void bindAndSkipsOnlyAffectTheBoundClassAndDeclaredSubtests(@TempDir Path dir) throws Exception {
        File sel = Files.write(dir.resolve("shop.sel"), String.join("\n", HOOKED).getBytes(StandardCharsets.UTF_8)).toFile();
        Map<String, Set<String>> req = new LinkedHashMap<String, Set<String>>();
        req.put("ui\\shop.sel", set("cart (1)"));
        RerunScope.request(req);
        assertNull(RerunScope.bind("ui/shop.sel", "gen.Shop", sel, "off"), "shared contexts: whole script");
        String line = RerunScope.bind("ui/shop.sel", "gen.Shop", sel, "subtest");
        assertNotNull(line);
        assertTrue(line.contains("ui/shop.sel runs subtest \"cart\"") && line.contains("3 others skipped"), line);
        assertTrue(RerunScope.skips("gen.Shop", "search (1)"));
        assertFalse(RerunScope.skips("gen.Shop", "cart (1)"));
        assertFalse(RerunScope.skips("gen.Shop", "fill (1)"), "a func always runs");
        assertFalse(RerunScope.skips("gen.Shop", "beforeEach"), "a hook always runs");
        assertFalse(RerunScope.skips("gen.Other", "search (1)"), "another script is not affected");
        assertEquals("search", RerunScope.subtestName("gen.Shop", "search (2) (q:x)"));
        assertTrue(RerunScope.plansByScript().containsKey("ui/shop.sel"));
        // a script that was not requested is never bound
        assertNull(RerunScope.bind("ui/other.sel", "gen.Other", sel, "subtest"));
        RerunScope.clear();
        assertFalse(RerunScope.skips("gen.Shop", "search (1)"));
    }

    @Test
    void aThreadRequestDoesNotLeakToOtherThreads(@TempDir Path dir) throws Exception {
        File sel = Files.write(dir.resolve("plain.sel"), String.join("\n", PLAIN).getBytes(StandardCharsets.UTF_8)).toFile();
        Map<String, Set<String>> req = new LinkedHashMap<String, Set<String>>();
        req.put("plain.sel", set("b (1)"));
        RerunScope.requestForThread(req);
        AtomicBoolean other = new AtomicBoolean(true);
        Thread t = new Thread(() -> other.set(RerunScope.bind("plain.sel", "gen.Plain2", sel, "subtest") != null));
        t.start();
        t.join();
        assertFalse(other.get(), "no request on that thread");
        assertNotNull(RerunScope.bind("plain.sel", "gen.Plain", sel, "subtest"));
        assertTrue(RerunScope.skips("gen.Plain", "a (1)"));
        RerunScope.requestForThread(null);
        assertFalse(RerunScope.skips("gen.Plain", "a (1)"), "the console run's bindings end with it");
    }

    @Test
    void anUnreadableScriptRunsWhole(@TempDir Path dir) {
        Map<String, Set<String>> req = new LinkedHashMap<String, Set<String>>();
        req.put("gone.sel", set("a (1)"));
        RerunScope.request(req);
        assertNull(RerunScope.bind("gone.sel", "gen.Gone", dir.resolve("gone.sel").toFile(), "subtest"));
        assertFalse(RerunScope.skips("gen.Gone", "b (1)"));
    }
}
