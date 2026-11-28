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
package com.gatf.selenium.context;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.logging.Level;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.logging.LogType;
import org.openqa.selenium.logging.LoggingPreferences;
import org.openqa.selenium.remote.CapabilityType;

/**
 * Δ240g: {@code browserContexts: worker} reused no browser on the Δ239 bench (5 identical scripts: 5 launches, 4
 * retired, "this script asks for another browser or other options"). The key a script adopted its new browser under
 * was taken after the launch, and launching a local ChromeDriver writes the binary Selenium Manager resolved into the
 * options (and drops browserVersion), so it never equalled the next script's key, taken before its launch.
 */
class LaunchKeysTest {

    /** The options `open chrome` builds for the bench's driver config (DriverInitCodegen + addWdm + __workerKey__). */
    static ChromeOptions benchOptions(String arguments) {
        LoggingPreferences lp = new LoggingPreferences();
        lp.enable(LogType.BROWSER, Level.ALL);
        ChromeOptions o = new ChromeOptions();
        o.setCapability(ChromeOptions.LOGGING_PREFS, lp);
        o.setCapability(CapabilityType.ACCEPT_INSECURE_CERTS, true);
        o.addArguments(java.util.Arrays.asList((arguments + " --ignore-certificate-errors --remote-allow-origins=*").trim().split("\\s+")));
        Map<String, Object> prefs = new HashMap<String, Object>();
        o.setExperimentalOption("prefs", prefs);
        o.setCapability("webSocketUrl", true);   // addWdm (Δ212, BiDi-first) and __workerKey__ (wantsBidi)
        return o;
    }

    /** What ChromeDriver.generateExecutor does to the options it was given when Selenium Manager found the browser. */
    static void launch(ChromeOptions o) {
        o.setBinary("/opt/google/chrome/chrome");
        o.setCapability("browserVersion", (Object) null);
    }

    static String key(ChromeOptions o) {
        return WorkerPool.fingerprint("chrome", o.asMap());
    }

    @Test
    void theSameConfigBuiltForTwoScriptsFingerprintsEqual() {
        assertThat(key(benchOptions("--headless=new"))).isEqualTo(key(benchOptions("--headless=new")));
    }

    @Test
    void launchingChangesTheOptionsSoAKeyTakenAfterItNeverMatched() {
        ChromeOptions first = benchOptions("--headless=new");
        String before = key(first);
        launch(first);
        // the root cause: the old adopt-time key differs from what the next script asks the pool for
        assertThat(key(first)).isNotEqualTo(before);
        assertThat(key(benchOptions("--headless=new"))).isEqualTo(before);
    }

    @Test
    void theKeyAdoptedUnderIsTheKeyLookedUpWith() {
        LaunchKeys keys = new LaunchKeys();
        ChromeOptions o = benchOptions("--headless=new");
        String looked = keys.before("chrome", () -> key(o));
        launch(o);
        assertThat(keys.after("chrome", () -> key(o))).isEqualTo(looked);
        // used once: a second browser launched without a lookup is keyed from its own options
        assertThat(keys.after("chrome", () -> "computed")).isEqualTo("computed");
        assertThat(keys.after(null, () -> "computed")).isEqualTo("computed");
        assertThat(keys.before(null, () -> "k")).isEqualTo("k");
        assertThat(keys.after(null, () -> "again")).isEqualTo("again");
    }

    @Test
    void realDifferencesStillGetAnotherBrowser() {
        String headless = key(benchOptions("--headless=new"));
        assertThat(key(benchOptions(""))).isNotEqualTo(headless);
        ChromeOptions other = benchOptions("--headless=new");
        other.setBinary("/opt/other/chrome");   // GATF_CHROME_BINARY / -Dgatf.chrome.binary, applied before the launch
        assertThat(key(other)).isNotEqualTo(headless);
        assertThat(WorkerPool.fingerprint("edge", benchOptions("--headless=new").asMap())).isNotEqualTo(headless);
    }

    /** The bench shape driven through the pool as SeleniumTest drives it: acquire, else launch + adopt, release. */
    @Test
    void fiveIdenticalScriptsShareOneBrowser() {
        List<String> log = new ArrayList<String>();
        final List<Object> launched = new ArrayList<Object>();
        WorkerPool<Object> pool = new WorkerPool<Object>(new WorkerPool.Port<Object>() {
            public boolean alive(Object b) { return true; }
            public List<String> contexts(Object b) { return new ArrayList<String>(); }
            public void dispose(Object b, String c) { }
            public void quit(Object b) { }
        }, WorkerPool.DEFAULT_RECYCLE, log::add);
        Object worker = new Object();
        for (int i = 0; i < 5; i++) {
            Object script = new Object();
            LaunchKeys keys = new LaunchKeys();   // one per SeleniumTest instance, i.e. per script
            ChromeOptions o = benchOptions("--headless=new");
            Object b = pool.acquire(worker, script, keys.before("chrome", () -> key(o)), x -> "ctx");
            if (b == null) {
                launch(o);
                b = new Object();
                launched.add(b);
                assertThat(pool.adopt(worker, script, keys.after("chrome", () -> key(o)), b, null, x -> "ctx")).isTrue();
            }
            assertThat(pool.release(script, b)).isTrue();
        }
        pool.shutdown();
        assertThat(launched).hasSize(1);
        assertThat(log).noneMatch(l -> l.contains("replacing a worker browser"));
        assertThat(pool.summary()).startsWith("1 browser launch(es), 4 script(s) on a reused browser, 0 browser(s) retired early");
    }
}
