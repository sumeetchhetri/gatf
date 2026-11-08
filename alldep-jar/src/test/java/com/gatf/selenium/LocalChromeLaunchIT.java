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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.File;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.chrome.ChromeDriverService;
import org.openqa.selenium.chrome.ChromeOptions;

/**
 * Δ233 accept, on a real local Chrome: the options a plain {@code open chrome} builds (the argv expression DriverInitCodegen
 * emits for the driver config's {@code arguments}, compiled and run, then addWdm's binary override) launch the browser. A fake {@code -Dgatf.chrome.binary} path fails
 * the launch WITH that path in the message (so it was used), and a quoted {@code --user-agent="..."} reaches Chrome as
 * one switch. Runs when a chromedriver is on the PATH (or {@code webdriver.chrome.driver} is set).
 */
class LocalChromeLaunchIT {

    static final String FAKE = new File(System.getProperty("java.io.tmpdir"), "gatf-233-no-such-chrome/chrome").getAbsolutePath();

    /** What the generated plain `open chrome` + SeleniumTest.addWdm put on the ChromeOptions (local, no Grid/cloud). */
    static ChromeOptions plainOpenChrome(String arguments, String binaryProp) {
        ChromeOptions o = new ChromeOptions();
        // the argv expression DriverInitCodegen emits for `open chrome`, compiled and run
        String[] managed = { "--ignore-certificate-errors", "--remote-allow-origins=*" };
        List<String> argv;
        try {
            argv = DriverInitCodegenArgsTest.eval(DriverInitCodegen.argvExpr(arguments, Command.withManagedArgs(arguments, managed), managed));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        o.addArguments(argv);
        SeleniumTest.applyChromeBinary(o, LocalChromeBinary.configured(null, binaryProp));
        return o;
    }

    static boolean chromedriver() {
        if (System.getProperty("webdriver.chrome.driver") != null) return true;
        String path = System.getenv("PATH");
        if (path == null) return false;
        for (String p : path.split(File.pathSeparator)) if (new File(p, "chromedriver").canExecute()) return true;
        return false;
    }

    static ChromeDriverService service() {
        return new ChromeDriverService.Builder().withBuildCheckDisabled(true).build();
    }

    @Test
    void fakeBinaryPathIsUsedAndNamedInTheFailure() {
        assumeTrue(chromedriver(), "no chromedriver on the PATH");
        ChromeOptions o = plainOpenChrome("--headless=new --no-sandbox", FAKE);
        Exception e = assertThrows(Exception.class, () -> new ChromeDriver(service(), o).quit());
        assertTrue(String.valueOf(e.getMessage()).contains(FAKE), "the failure names the configured binary: " + e.getMessage());
    }

    @Test
    void quotedArgumentIsOneSwitch() {
        assumeTrue(chromedriver(), "no chromedriver on the PATH");
        String bin = LocalChromeBinary.configured();   // a real binary, if the environment picks one
        ChromeOptions o = plainOpenChrome("--headless=new --no-sandbox --disable-gpu --user-agent=\"GATF 233 agent\"", bin);
        WebDriver d = new ChromeDriver(service(), o);
        try {
            assertEquals("GATF 233 agent", ((JavascriptExecutor) d).executeScript("return navigator.userAgent"));
        } finally {
            d.quit();
        }
    }
}
