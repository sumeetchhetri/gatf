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

import java.io.PrintWriter;
import java.io.StringWriter;

import org.junit.jupiter.api.Test;

/** Δ230: what escapes SeleniumTest.execute is classified, and its message never carries URL credentials. */
class BrowserStartFailureTest {

    @Test
    void aNonStepErrorBecomesAStartFailureWithTheFirstLineOfItsCause() {
        RuntimeException cause = new RuntimeException("Could not start a new session. Possible causes are invalid address\nBuild info: x");
        Throwable t = BrowserStartFailure.classify(null, cause);
        assertThat(t).isInstanceOf(BrowserStartFailure.class).hasCause(cause);
        assertThat(t.getMessage()).isEqualTo("Browser did not start: Could not start a new session. Possible causes are invalid address");
        assertThat(BrowserStartFailure.isStartFailure(t.getMessage())).isTrue();
        assertThat(BrowserStartFailure.classify(null, t)).isSameAs(t);
    }

    @Test
    void stepFailuresAndNullAreLeftAlone() {
        SeleniumTest.FailureException fe = new SeleniumTest.FailureException(new RuntimeException("Element not found"));
        assertThat(BrowserStartFailure.classify(null, fe)).isSameAs(fe);
        assertThat(BrowserStartFailure.classify(null, null)).isNull();
        assertThat(BrowserStartFailure.isStartFailure("Element not found")).isFalse();
        assertThat(BrowserStartFailure.isStartFailure(null)).isFalse();
        OutOfMemoryError oom = new OutOfMemoryError("x");
        assertThat(BrowserStartFailure.classify(null, oom)).as("a JVM error is not a browser failure").isSameAs(oom);
    }

    /** A script with sessions but no real browser: only session bookkeeping is exercised. */
    static final class Toy extends SeleniumTest {
        Toy() { super(null, null, 0); }
        @Override public void close() { }
        @Override public SeleniumTest copy(com.gatf.executor.core.AcceptanceTestContext ctx, int index) { return this; }
        @Override public java.util.List<SeleniumTestSession> execute(org.openqa.selenium.logging.LoggingPreferences lp, String outPath) { return null; }
        private int sessions;
        void session(String name) { addTest(name, "chrome"); setSession(null, sessions++, true); }
        void driver(org.openqa.selenium.WebDriver d) { set___d___(d); }
    }

    private static <T> T stub(Class<T> type, java.util.function.Function<String, Object> answer) {
        return type.cast(java.lang.reflect.Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] { type },
                (p, m, a) -> m.getName().equals("toString") ? type.getSimpleName() : answer.apply(m.getName())));
    }

    @Test
    void onlyASessionWithoutADriverIsAStartFailure() {
        Toy t = new Toy();
        RuntimeException e = new RuntimeException("Stopped Execution");
        assertThat(BrowserStartFailure.classify(t, e)).as("no session at all").isInstanceOf(BrowserStartFailure.class);
        t.session("first");
        assertThat(BrowserStartFailure.classify(t, e)).as("session, driver not started").isInstanceOf(BrowserStartFailure.class);
        org.openqa.selenium.WebDriver.Timeouts to = stub(org.openqa.selenium.WebDriver.Timeouts.class, n -> null);
        org.openqa.selenium.WebDriver.Options op = stub(org.openqa.selenium.WebDriver.Options.class, n -> n.equals("timeouts") ? to : null);
        t.driver(stub(org.openqa.selenium.WebDriver.class, n -> n.equals("manage") ? op : null));
        assertThat(BrowserStartFailure.classify(t, e)).as("a browser is open: not a start failure").isSameAs(e);
        t.session("second");
        assertThat(BrowserStartFailure.classify(t, e)).as("the second browser did not start").isInstanceOf(BrowserStartFailure.class);
    }

    @Test
    void noMessageUsesTheClassNameAndBlankLinesAreSkipped() {
        assertThat(BrowserStartFailure.message(new IllegalStateException())).isEqualTo("Browser did not start: java.lang.IllegalStateException");
        assertThat(BrowserStartFailure.message(new RuntimeException("\n  \nreal reason\n"))).isEqualTo("Browser did not start: real reason");
    }

    @Test
    void urlCredentialsAreMaskedInTheMessageAndTheTraceHeader() {
        RuntimeException cause = new RuntimeException("Could not reach http://admin:hunter2@grid.local:4444/wd/hub and HTTPS://u@h/x");
        Throwable t = BrowserStartFailure.classify(null, cause);
        assertThat(t.getMessage()).doesNotContain("hunter2").doesNotContain("admin:").contains("http://***@grid.local:4444/wd/hub")
                .contains("HTTPS://***@h/x");
        assertThat(t.toString()).doesNotContain("hunter2");
        assertThat(BrowserStartFailure.maskUserInfo("mailto:a@b.c and http://host/a@b")).isEqualTo("mailto:a@b.c and http://host/a@b");
        assertThat(BrowserStartFailure.maskUserInfo("http://u:p@ss@grid:4444/wd")).as("a raw @ in the password").isEqualTo("http://***@grid:4444/wd");
        StringWriter w = new StringWriter();
        t.printStackTrace(new PrintWriter(w));
        assertThat(w.toString()).as("Caused by lines too").doesNotContain("hunter2").contains("Caused by");
        assertThat(org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace(t)).doesNotContain("hunter2");
    }
}
