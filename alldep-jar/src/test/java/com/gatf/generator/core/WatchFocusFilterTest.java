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
package com.gatf.generator.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.TestFilter;

/**
 * Δ181 (Δ142 carry): a {@code --watch} re-run combines its focus with the user's {@code --grep}/{@code --tag} as an
 * AND. Built end to end from the pure pieces: the planner's run → the child's arguments → {@code gatf test} argument
 * parsing → the child's {@link TestFilter}, exactly as GatfCli builds it.
 */
class WatchFocusFilterTest {

    @TempDir
    File cwd;

    /** The filter the child JVM of one watch run ends up with (GatfCli: new TestFilter(...).focusing(focus)). */
    private TestFilter child(List<String> userArgs, WatchPlanner.Run run) {
        List<String> args = new ArrayList<String>(userArgs);
        args.add(0, "gatf-config.xml");
        args.addAll(WatchPlanner.childArgs(run));
        TestCommandArgs t = TestCommandArgs.parse(args.toArray(new String[0]), cwd);
        return new TestFilter(t.grep, t.grepInvert, t.tags).focusing(t.focus);
    }

    private static Set<String> set(String... s) { return new TreeSet<String>(Arrays.asList(s)); }

    static final String LOGIN_SMOKE = "tests/ui/login.sel @smoke", LOGIN_SLOW = "tests/ui/login-slow.sel",
            CART_SMOKE = "tests/ui/cart.sel @smoke", CART_FULL = "tests/ui/cart-full.sel @regression";

    @Test
    void aFocusedReRunStaysInsideTheUsersTag() {
        // the user watches only @smoke; login.sel and login-slow.sel changed (both known suites)
        List<WatchPlanner.Run> plan = WatchPlanner.afterChange(set("tests/ui/login.sel", "tests/ui/login-slow.sel"),
                Collections.<String>emptyList(), set("login.sel", "login-slow.sel", "cart.sel"));
        assertEquals(1, plan.size());
        TestFilter f = child(Arrays.asList("--tag", "@smoke"), plan.get(0));
        assertTrue(f.matches(LOGIN_SMOKE), f.describe());
        assertFalse(f.matches(LOGIN_SLOW), "changed, but not @smoke: the user's filter still applies (AND)");
        assertFalse(f.matches(CART_SMOKE), "@smoke, but unchanged: the focus still applies (AND)");
    }

    @Test
    void theOldOrCombinationWouldHaveRunTheWrongTests() {
        // what a child got before Δ181 if focus had stayed on: the run's patterns as --grep, OR'd with --tag
        WatchPlanner.Run run = WatchPlanner.afterChange(set("tests/ui/login-slow.sel"), Collections.<String>emptyList(),
                set("login-slow.sel")).get(0);
        TestFilter or = new TestFilter(run.grep, Collections.<String>emptyList(), Arrays.asList("@smoke"));
        assertTrue(or.matches(CART_SMOKE), "OR: every @smoke test re-runs on any save");
        TestFilter and = child(Arrays.asList("--tag", "@smoke"), run);
        assertFalse(and.matches(CART_SMOKE));
        assertFalse(and.matches(LOGIN_SLOW));
    }

    @Test
    void grepAndFailedFirstStepsAreAndedToo() {
        List<String> failed = Collections.singletonList(WatchPlanner.fileGrep("cart-full.sel"));
        List<WatchPlanner.Run> plan = WatchPlanner.full(failed);   // Enter: failed first, then the rest
        TestFilter first = child(Arrays.asList("--grep", "cart"), plan.get(0));
        assertTrue(first.matches(CART_FULL));
        assertFalse(first.matches(CART_SMOKE), "the failed step runs only the failures");
        TestFilter rest = child(Arrays.asList("--grep", "cart"), plan.get(1));
        assertTrue(rest.matches(CART_SMOKE));
        assertFalse(rest.matches(CART_FULL), "the rest step skips what the failed step ran");
        assertFalse(rest.matches(LOGIN_SMOKE), "and stays inside --grep cart");
    }

    @Test
    void withoutAUserFilterTheFocusAloneSelects() {
        WatchPlanner.Run run = WatchPlanner.afterChange(set("tests/ui/login.sel"), Collections.<String>emptyList(), set("login.sel")).get(0);
        assertEquals(Arrays.asList("--focus", WatchPlanner.fileGrep("login.sel")), WatchPlanner.childArgs(run));
        TestFilter f = child(Collections.<String>emptyList(), run);
        assertTrue(f.matches(LOGIN_SMOKE));
        assertFalse(f.matches(LOGIN_SLOW));
        assertFalse(f.matches(CART_SMOKE));
        assertTrue(child(Collections.<String>emptyList(), WatchPlanner.full(Collections.<String>emptyList()).get(0)).isEmpty());
    }

    @Test
    void focusIsDescribedAndItsRegexIsChecked() {
        TestFilter f = new TestFilter(Arrays.asList("cart"), null, null).focusing(Arrays.asList("alpha", "beta"));
        assertEquals("--grep cart --focus alpha --focus beta", f.describe());
        assertFalse(f.isEmpty());
        assertTrue(new TestFilter(null, null, null).focusing(Arrays.asList("x")).matches("x.sel"));
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> new TestFilter(null, null, null).focusing(Arrays.asList("(")));
        assertTrue(e.getMessage().contains("invalid --focus regex"), e.getMessage());
        // --changed keeps the focus
        TestFilter c = f.excludingScripts(Arrays.asList("tests/ui/cart-alpha.sel"), "changed");
        assertFalse(c.matches("tests/ui/cart-alpha.sel"), "excluded by --changed");
        assertFalse(c.matches("tests/ui/cart-full.sel"), "neither alpha nor beta");
        assertFalse(c.matches("tests/ui/login-beta.sel"), "not --grep cart");
        assertTrue(c.matches("tests/ui/cart-beta.sel"));
    }

    @Test
    void theUserCannotPassFocusToWatchItself() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                () -> TestCommandArgs.parse(new String[] { "gatf-config.xml", "--watch", "--focus", "x" }, cwd));
        assertTrue(e.getMessage().contains("--focus can't be combined with --watch"), e.getMessage());
        TestCommandArgs t = TestCommandArgs.parse(new String[] { "gatf-config.xml", "--focus=a", "--focus", "b" }, cwd);
        assertEquals(Arrays.asList("a", "b"), t.focus);
        assertTrue(TestCommandArgs.USAGE.contains("[--focus RE]..."));
    }
}
