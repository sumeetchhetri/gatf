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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.logging.LoggingPreferences;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.rerun.RerunScope;

/**
 * Δ235 (R3): the real {@code SeleniumTest.___invoke_sub_test_dyn___} with a bound {@link RerunScope} plan: a subtest the
 * plan leaves out is reported through {@code __skip_subtest__} and its method never runs; the kept subtest, funcs and hooks
 * run. The generated subtest method is stood in for by {@code __st__0}, with the generated signature.
 */
class RerunSubtestSkipTest {

    static final class Harness extends SeleniumTest {
        final List<String> ran = new ArrayList<String>(), skipped = new ArrayList<String>();
        Harness() { super(null, null, 0); }
        List<WebElement> __st__0(String sf, WebDriver a, WebDriver b, SearchContext c, LoggingPreferences l) {
            ran.add(sf);
            return null;
        }
        @Override protected void __skip_subtest__(String stname, String sfname, String reason) { skipped.add(stname + "|" + sfname + "|" + reason); }
        @Override public void close() {}
        @Override public SeleniumTest copy(AcceptanceTestContext ctx, int index) { return this; }
        @Override public List<SeleniumTestSession> execute(LoggingPreferences ___lp___, String outPath) { return null; }
    }

    @AfterEach
    void reset() {
        RerunScope.clear();
    }

    @Test
    void onlyTheSelectedSubtestRunsAndTheOthersAreSkippedWithTheRerunReason(@TempDir Path dir) throws Throwable {
        File sel = Files.write(dir.resolve("shop.sel"), String.join("\n", Arrays.asList("open chrome", "beforeEach", "{", "}",
                "func \"fill\"", "{", "}", "subtest \"search\"", "{", "}", "subtest \"cart\"", "{", "}")).getBytes(StandardCharsets.UTF_8)).toFile();
        Map<String, Set<String>> req = new LinkedHashMap<String, Set<String>>();
        req.put("shop.sel", new LinkedHashSet<String>(Arrays.asList("cart (1)")));
        RerunScope.request(req);
        assertNotNull(RerunScope.bind("shop.sel", Harness.class.getName(), sel, "subtest"));

        Harness h = new Harness();
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "search (1)", null, null, null, null);
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "cart (1)", null, null, null, null);
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "fill (1) (q:x)", null, null, null, null);
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "beforeEach", null, null, null, null);
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "search (2) (q:y)", null, null, null, null);
        assertEquals(Arrays.asList("cart (1)", "fill (1) (q:x)", "beforeEach"), h.ran);
        assertEquals(Arrays.asList("search|search (1)|" + RerunScope.REASON, "search|search (2) (q:y)|" + RerunScope.REASON), h.skipped);
        assertEquals("Skipped (" + RerunScope.REASON + ")", SeleniumTest.SeleniumTestResult.skipMessage(RerunScope.REASON));
        assertEquals("Skipped (fixme)", SeleniumTest.SeleniumTestResult.skipMessage("fixme"));
    }

    @Test
    void withoutAPlanEverySubtestRuns() throws Throwable {
        Harness h = new Harness();
        h.___invoke_sub_test_dyn___(Harness.class, "__st__0", "search (1)", null, null, null, null);
        assertEquals(Arrays.asList("search (1)"), h.ran);
        assertEquals(0, h.skipped.size());
    }
}
