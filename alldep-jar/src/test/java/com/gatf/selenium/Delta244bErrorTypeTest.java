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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.logging.LoggingPreferences;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.report.ReportHandler;
import com.gatf.selenium.SeleniumTest.FailSubTestException;
import com.gatf.selenium.SeleniumTest.FailureException;
import com.gatf.selenium.SeleniumTest.SeleniumTestResult;
import com.gatf.selenium.SeleniumTest.SubTestException;

/** Δ244b (D2): a failure keeps its type on the console, in the report, the playTest error tuple and .data.json. */
class Delta244bErrorTypeTest {

    /** A generated script with no browser: enough for pushResult and a result. */
    static class Toy extends SeleniumTest {
        Toy() {
            super(null, null, 0);
        }

        public void close() {
        }

        public SeleniumTest copy(AcceptanceTestContext ctx, int index) {
            return this;
        }

        public List<SeleniumTestSession> execute(LoggingPreferences lp, String outPath) {
            return Collections.emptyList();
        }

        public List<WebElement> __st__1(String n, WebDriver a, WebDriver b, SearchContext c, LoggingPreferences l) {
            return Collections.emptyList();
        }

        Toy prime() {
            if (get__sessions__().isEmpty()) addTest(null, "-");
            setSession(null, -1, true);
            return this;
        }

        FailureException fail(Throwable why) {
            prime();
            try {
                pushResult(new SeleniumTestResult(this, why));
            } catch (FailureException fe) {
                return fe;
            }
            throw new AssertionError("pushResult did not fail");
        }
    }

    @Test
    void aJavaBlocksNumberFormatExceptionKeepsItsTypeInTheTuple() {
        // base: details = {"", 0, "", "empty String"}: the type was lost
        FailureException fe = new Toy().fail(new NumberFormatException("empty String"));
        Object[] d = fe.getDetails();
        assertThat(d).hasSize(5);
        assertThat(d[3]).isEqualTo("NumberFormatException: empty String");
        assertThat(d[4]).isEqualTo("NumberFormatException");
        assertThat(ErrorType.typeOf(d)).isEqualTo("NumberFormatException");
    }

    @Test
    void gatfsOwnFailuresKeepTheirMessageAndHaveNoType() {
        FailureException fe = new Toy().fail(new com.gatf.GatfAssert.GatfAssertionError("Element not found by selector id@'x' at line number 3 ", null, null));
        assertThat(fe.getDetails()[3]).isEqualTo("Element not found by selector id@'x' at line number 3 ");
        assertThat(fe.getDetails()[4]).isNull();
        assertThat(ErrorType.of(new FailSubTestException("failed on purpose"))).isNull();
        assertThat(ErrorType.message(new FailSubTestException("failed on purpose"))).isEqualTo("failed on purpose");
        assertThat(ErrorType.of(new AssertionError("x"))).isNull();
        assertThat(ErrorType.of(new RuntimeException("Stopped Execution"))).isNull();
        assertThat(ErrorType.of(new XpathLocator.InvalidXpath("count(//a)", XpathLocator.NOT_A_NODE_SET, null))).isNull();
        // GATF's own "Invalid XPATH expression" keeps its message: the browser error under it is not shown as the type
        assertThat(ErrorType.of(new SeleniumTest.XPathException(new RuntimeException("x")))).isNull();
    }

    @Test
    void wrappersAreSeenThrough() {
        NumberFormatException nfe = new NumberFormatException("empty String");
        assertThat(ErrorType.of(new FailureException(nfe))).isEqualTo("NumberFormatException");
        assertThat(ErrorType.message(new FailureException(nfe))).isEqualTo("NumberFormatException: empty String");
        assertThat(ErrorType.of(new SubTestException("st", nfe))).isEqualTo("NumberFormatException");
        assertThat(ErrorType.of(new RuntimeException(nfe))).isEqualTo("NumberFormatException");
        assertThat(ErrorType.message(new RuntimeException(nfe))).isEqualTo("NumberFormatException: empty String");
        assertThat(ErrorType.of(new java.lang.reflect.InvocationTargetException(new ArithmeticException("/ by zero")))).isEqualTo("ArithmeticException");
        assertThat(ErrorType.message(new NullPointerException())).isEqualTo("NullPointerException");
        assertThat(ErrorType.message(new IllegalStateException("NumberFormatException: x"))).isEqualTo("IllegalStateException: NumberFormatException: x");
        assertThat(ErrorType.message(new IllegalStateException("IllegalStateException: already"))).isEqualTo("IllegalStateException: already");
        assertThat(ErrorType.message(null)).isNull();
        assertThat(ErrorType.line(new NumberFormatException("empty String\nmore"), 1114, "tests/a.sel"))
                .isEqualTo("NumberFormatException: empty String (line 1114 in tests/a.sel)");
        assertThat(ErrorType.line(new NumberFormatException("x"), 0, null)).isEqualTo("NumberFormatException: x");
        assertThat(ErrorType.typeOf(new Object[] { "", 0, "", "m" })).isNull();
    }

    @Test
    void theReportLogAndTheDataJsonCarryTheType(@TempDir Path dir) throws Exception {
        SeleniumTestResult r = new SeleniumTestResult(new Toy().prime(), new NumberFormatException("empty String"));
        assertThat(r.getLogs().get("gatf").getAll().get(0).getMessage()).isEqualTo("NumberFormatException: empty String");
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setOutFilesBasePath(dir.toString());
        cfg.setOutFilesDir("out");
        Files.createDirectories(dir.resolve("out").resolve("1"));
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(cfg);
        ReportHandler.doSeleniumTestReport("1", "t-1", new Object[] { "t.sel", "", "T.java", "" }, r, ctx, null);
        File json = dir.resolve("out").resolve("1").resolve("t-1.data.json").toFile();
        Map<?, ?> data = new ObjectMapper().readValue(json, Map.class);
        assertThat(data.get("errorType")).isEqualTo("NumberFormatException");
        assertThat(data.containsKey("errorType")).isTrue();
    }
}
