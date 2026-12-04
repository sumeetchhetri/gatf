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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.NoSuchSessionException;
import org.openqa.selenium.WebDriverException;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.selenium.cdp.CdpException;

/**
 * Δ243a items 2-4: the paused file the UI reads (relative to the test dir, '/' separators, the imported file when the
 * pause is inside one), the pause loop (one message, ends on interrupt or stop), and the closed-browser one-liner.
 */
class Delta243aRunnerTest {

    @TempDir
    Path tmp;

    // ---- item 2: the paused file --------------------------------------------------------------------------------

    @Test
    void pausedFileIsRelativeWithSlashesOnWindowsAndUnixPaths() {
        // the reported Windows installs: D:\gatf-jar and F:\...\gatf-jar, any separator and drive-letter case
        assertThat(PauseGate.pausedFile("D:\\gatf-jar\\tests\\Billing\\Gap_140226.sel", "D:\\gatf-jar\\tests")).isEqualTo("Billing/Gap_140226.sel");
        assertThat(PauseGate.pausedFile("d:/gatf-jar/tests/Common.sel", "D:\\gatf-jar\\tests\\")).isEqualTo("Common.sel");
        assertThat(PauseGate.pausedFile("F:\\work\\qa\\gatf-jar\\tests\\ui\\login.sel", "f:\\work\\qa\\gatf-jar\\tests")).isEqualTo("ui/login.sel");
        assertThat(PauseGate.pausedFile("/home/qa/gatf/tests/ui/login.sel", "/home/qa/gatf/tests")).isEqualTo("ui/login.sel");
        // a file outside the test dir keeps its full path, with '/'
        assertThat(PauseGate.pausedFile("E:\\shared\\Common.sel", "D:\\gatf-jar\\tests")).isEqualTo("E:/shared/Common.sel");
        // a sibling folder that only shares a prefix is not under the base
        assertThat(PauseGate.pausedFile("D:\\gatf-jar\\tests2\\a.sel", "D:\\gatf-jar\\tests")).isEqualTo("D:/gatf-jar/tests2/a.sel");
        // idempotent: the handler applies it again to what a call site stored
        assertThat(PauseGate.pausedFile("Billing/Gap_140226.sel", "D:\\gatf-jar\\tests")).isEqualTo("Billing/Gap_140226.sel");
        assertThat(PauseGate.pausedFile(null, "D:\\gatf-jar\\tests")).isNull();
    }

    @Test
    void testDirJoinsBaseAndTestCaseDir() {
        assertThat(PauseGate.testDir(null, "tests")).isNull();
        assertThat(PauseGate.testDir(tmp.toString(), "tests")).isEqualTo(new File(tmp.toFile(), "tests").getAbsolutePath());
        assertThat(PauseGate.testDir(tmp.toString(), null)).isEqualTo(tmp.toFile().getAbsolutePath());
    }

    private AcceptanceTestContext ctx() throws Exception {
        Files.createDirectories(tmp.resolve("tests"));
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), tmp.resolve("gatf-config.xml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        return ctx;
    }

    @Test
    void aPauseInsideAnImportedFileReportsTheImportsRelativePathAndLine() throws Exception {
        AcceptanceTestContext ctx = ctx();
        Files.createDirectories(tmp.resolve("tests/lib"));
        Files.write(tmp.resolve("tests/lib/Common.sel"), ("subtest \"Login\"\n{\n    ?? css@\"#user\"\n    ?? css@\"#login-btn\"\n}\n").getBytes(StandardCharsets.UTF_8));
        Files.write(tmp.resolve("tests/main.sel"), ("import lib/Common.sel\nopen chrome\ngoto http://127.0.0.1/\n@call \"Login\"\n?? css@\"#home\"\n").getBytes(StandardCharsets.UTF_8));
        String code = Command.read(ctx.getResourceFile("main.sel"), new ArrayList<String>(), ctx).javacode();
        // every element search passes its own file and line: the pause position of a step inside the import is that file
        Matcher m = Pattern.compile("handleWaitFuncWL\\(.*?, \"([^\"]*)\", (\\d+) ,").matcher(code);
        List<String[]> calls = new ArrayList<String[]>();
        while (m.find()) calls.add(new String[] { m.group(1).replace("\\\\", "\\"), m.group(2) });
        String base = PauseGate.testDir(tmp.toString(), "tests");
        List<String> where = new ArrayList<String>();
        for (String[] c : calls) where.add(PauseGate.pausedFile(c[0], base) + ":" + c[1]);
        assertThat(where).contains("lib/Common.sel:3", "lib/Common.sel:4", "main.sel:5");
        // and the context reports what the run stored, as the UI reads it
        String importAbs = null;
        for (String[] c : calls) if (c[0].endsWith("Common.sel") && c[1].equals("4")) importAbs = c[0];
        ctx.setPausedLineNo(PauseGate.pausedFile(importAbs, base), 4);
        assertThat(ctx.getPausedFile()).isEqualTo("lib/Common.sel");
        assertThat(ctx.getPausedLineNo()).isEqualTo(4);
    }

    // ---- item 3: the pause loop ---------------------------------------------------------------------------------

    @Test
    void thePauseMessageIsPrintedOncePerPauseNotEverySecond() {
        AtomicInteger polls = new AtomicInteger();
        List<String> out = new ArrayList<String>();
        AtomicInteger onPause = new AtomicInteger();
        boolean paused = PauseGate.await(() -> polls.incrementAndGet() <= 20, () -> false, onPause::incrementAndGet, out::add, ms -> { }, 1);
        assertThat(paused).isTrue();
        assertThat(out).containsExactly(PauseGate.MESSAGE);
        assertThat(onPause.get()).isEqualTo(1);
        // not paused at all: nothing printed, nothing run
        out.clear();
        assertThat(PauseGate.await(() -> false, () -> false, onPause::incrementAndGet, out::add, ms -> { }, 1)).isFalse();
        assertThat(out).isEmpty();
        assertThat(onPause.get()).isEqualTo(1);
    }

    @Test
    void anInterruptEndsThePauseAndKeepsTheFlag() throws Exception {
        AtomicReference<Throwable> thrown = new AtomicReference<Throwable>();
        AtomicBoolean flagAfter = new AtomicBoolean();
        CountDownLatch inPause = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                PauseGate.await(() -> true, () -> false, inPause::countDown, s -> { }, Thread::sleep, 1000);
            } catch (Throwable e) {
                thrown.set(e);
                flagAfter.set(Thread.currentThread().isInterrupted());
            }
        });
        t.start();
        assertThat(inPause.await(5, TimeUnit.SECONDS)).isTrue();
        long t0 = System.nanoTime();
        t.interrupt();
        t.join(5000);
        assertThat(t.isAlive()).isFalse();
        assertThat(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - t0)).isLessThan(2000);
        assertThat(thrown.get()).isInstanceOf(RuntimeException.class).hasMessage("Stopped Execution");
        assertThat(flagAfter.get()).as("the interrupt flag is set again").isTrue();
    }

    @Test
    void aStopEndsThePauseEvenWhenTheUnpauseCameWithIt() {
        // stop while paused
        assertThatThrownBy(() -> PauseGate.await(() -> true, () -> true, () -> { }, s -> { }, ms -> { }, 1)).hasMessage("Stopped Execution");
        // the shutdown hook sets stop, then un-pauses: the loop may see "not paused" first; it still stops
        AtomicInteger polls = new AtomicInteger();
        AtomicBoolean stop = new AtomicBoolean();
        assertThatThrownBy(() -> PauseGate.await(() -> {
            if (polls.incrementAndGet() == 3) stop.set(true);   // the hook: stopExec() ...
            return polls.get() < 3;                              // ... then unPauseElSearch()
        }, () -> stop.getAndSet(false), () -> { }, s -> { }, ms -> { }, 1)).hasMessage("Stopped Execution");
        // a plain Continue (no stop) just returns
        AtomicInteger p2 = new AtomicInteger();
        assertThat(PauseGate.await(() -> p2.incrementAndGet() < 3, () -> false, () -> { }, s -> { }, ms -> { }, 1)).isTrue();
    }

    @Test
    void stopAllLiveStopsAndUnpausesAPausedContext() throws Exception {
        AcceptanceTestContext c = new AcceptanceTestContext();
        c.pauseElSearch();
        AtomicReference<Throwable> thrown = new AtomicReference<Throwable>();
        CountDownLatch inPause = new CountDownLatch(1);
        Thread t = new Thread(() -> {
            try {
                PauseGate.await(() -> c.isPauseElSearch(true), c::isStopExecSet, inPause::countDown, s -> { }, Thread::sleep, PauseGate.POLL_MS);
            } catch (Throwable e) {
                thrown.set(e);
            }
        });
        t.start();
        assertThat(inPause.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(AcceptanceTestContext.stopAllLive()).isGreaterThanOrEqualTo(1);
        t.join(3000);
        assertThat(t.isAlive()).isFalse();
        assertThat(thrown.get()).hasMessage("Stopped Execution");
        assertThat(c.isPauseElSearch(false)).isFalse();
    }

    // ---- item 4: a browser closed by hand -----------------------------------------------------------------------

    @Test
    void closedBrowserErrorsAreRecognised() {
        assertThat(BrowserClosed.isClosed(new NoSuchSessionException("invalid session id"))).isTrue();
        assertThat(BrowserClosed.isClosed(new WebDriverException("unknown error: invalid session id\nBuild info: ..."))).isTrue();
        assertThat(BrowserClosed.isClosed(new WebDriverException("chrome not reachable"))).isTrue();
        assertThat(BrowserClosed.isClosed(new WebDriverException("disconnected: not connected to DevTools\n  (failed to check if window was closed)"))).isTrue();
        assertThat(BrowserClosed.isClosed(new RuntimeException("wrapped", new CdpException("Page.navigate", CdpException.CLOSED, "the CDP connection closed (eof)")))).isTrue();
        assertThat(BrowserClosed.isClosed(new RuntimeException(new NoSuchSessionException("Session ID is null. Using WebDriver after calling quit()?")))).isTrue();
        // ordinary failures are not
        assertThat(BrowserClosed.isClosed(new WebDriverException("no such element: Unable to locate element"))).isFalse();
        assertThat(BrowserClosed.isClosed(new RuntimeException("Element not found by selector id@x at line number 3 "))).isFalse();
        assertThat(BrowserClosed.isClosed(new CdpException("Page.navigate", CdpException.TIMEOUT, "timed out"))).isFalse();
        assertThat(BrowserClosed.isClosed(null)).isFalse();
        // a cause cycle ends
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);
        assertThat(BrowserClosed.isClosed(a)).isFalse();
    }

    @Test
    void pageTextThatMentionsASessionIsNotAClosedBrowser() {
        // a web app's own "Invalid session id" (a JavaScript error, an assertion on the page text) must not stop the script
        assertThat(BrowserClosed.isClosed(new org.openqa.selenium.JavascriptException("javascript error: Invalid session ID, please log in again"))).isFalse();
        assertThat(BrowserClosed.isClosed(new RuntimeException("Expected 'Welcome' but was 'Invalid session id'"))).isFalse();
        assertThat(BrowserClosed.isClosed(new WebDriverException("no such element: Unable to locate element\nPage says: invalid session id"))).isFalse();
        assertThat(BrowserClosed.isClosed(new WebDriverException("chrome not reachable"))).isTrue();
        assertThat(BrowserClosed.isClosed(new RuntimeException("step failed", new WebDriverException("invalid session id")))).isTrue();
    }

    @Test
    void closedBrowserMessageIsOneLineWithLineAndFile() {
        assertThat(BrowserClosed.message(12, "Billing\\Gap_140226.sel")).isEqualTo("Browser was closed during the run (line 12 in Billing/Gap_140226.sel)");
        assertThat(BrowserClosed.message(0, "a.sel")).isEqualTo("Browser was closed during the run (in a.sel)");
        assertThat(BrowserClosed.message(3, null)).isEqualTo("Browser was closed during the run (line 3)");
        assertThat(BrowserClosed.message(0, "")).isEqualTo("Browser was closed during the run");
        assertThat(BrowserClosed.message(12, "x.sel")).doesNotContain("\n");
    }

    // ---- item 1: the pick verb ----------------------------------------------------------------------------------

    private static java.util.Map<String, Object> kind(String tag, String type, boolean ce) {
        java.util.Map<String, Object> k = new java.util.LinkedHashMap<String, Object>();
        k.put("tag", tag);
        k.put("type", type);
        k.put("ce", ce);
        k.put("role", "");
        return k;
    }

    @Test
    void aPickedFieldGetsTypeASelectGetsSelectAndTheRestClick() {
        assertThat(com.gatf.record.PickLocator.verb(kind("input", "", false))).isEqualTo("type");
        assertThat(com.gatf.record.PickLocator.verb(kind("INPUT", "Email", false))).isEqualTo("type");
        assertThat(com.gatf.record.PickLocator.verb(kind("input", "password", false))).isEqualTo("type");
        assertThat(com.gatf.record.PickLocator.verb(kind("textarea", null, false))).isEqualTo("type");
        assertThat(com.gatf.record.PickLocator.verb(kind("div", null, true))).isEqualTo("type");
        assertThat(com.gatf.record.PickLocator.verb(kind("select", null, false))).isEqualTo("select");
        assertThat(com.gatf.record.PickLocator.verb(kind("input", "checkbox", false))).isEqualTo("click");
        assertThat(com.gatf.record.PickLocator.verb(kind("input", "submit", false))).isEqualTo("click");
        assertThat(com.gatf.record.PickLocator.verb(kind("a", null, false))).isEqualTo("click");
        assertThat(com.gatf.record.PickLocator.verb(null)).isEqualTo("click");
        java.util.Map<String, Object> c = new java.util.LinkedHashMap<String, Object>();
        c.put("s", "testid");
        c.put("v", "email");
        c.put("n", 1);
        java.util.Map<String, Object> r = com.gatf.record.PickLocator.rank(java.util.List.of(c), null, kind("input", "email", false));
        assertThat(r).containsEntry("verb", "type").containsEntry("line", "type \"\" testid@email").containsEntry("locator", "testid@email");
        r = com.gatf.record.PickLocator.rank(java.util.List.of(c), null, kind("select", "", false));
        assertThat(r).containsEntry("verb", "select").containsEntry("line", "select index@0 testid@email");
        r = com.gatf.record.PickLocator.rank(java.util.List.of(c), null);
        assertThat(r).containsEntry("verb", "click").containsEntry("line", "click testid@email");
        // a page-supplied kind is bounded before it is read
        java.util.Map<String, Object> big = kind("x".repeat(500), "y".repeat(500), false);
        big.put("ce", "yes");
        assertThat(com.gatf.record.PickLocator.boundedKind(big)).containsEntry("ce", false);
        assertThat(((String) com.gatf.record.PickLocator.boundedKind(big).get("tag")).length()).isEqualTo(32);
        assertThat(com.gatf.record.PickLocator.boundedKind("not a map")).isNull();
        java.util.Map<String, Object> raw = new java.util.LinkedHashMap<String, Object>();
        raw.put("type", "pick");
        raw.put("cand", java.util.List.of(c));
        assertThat(com.gatf.record.PickLocator.boundedPick(raw)).doesNotContainKey("kind");
        raw.put("kind", kind("textarea", "", false));
        assertThat(com.gatf.record.PickLocator.boundedPick(raw)).containsKey("kind");
    }

    @Test
    void rankRequestTakesAnOptionalKind() throws Exception {
        com.fasterxml.jackson.databind.ObjectMapper om = new com.fasterxml.jackson.databind.ObjectMapper();
        com.gatf.record.PickLocator.Json json = b -> om.readValue(b, Object.class);
        byte[] b = "{\"cand\":[{\"s\":\"testid\",\"v\":\"q\",\"n\":1}],\"sel\":null,\"kind\":{\"tag\":\"input\",\"type\":\"search\"}}".getBytes(StandardCharsets.UTF_8);
        com.gatf.record.PickLocator.Reply r = com.gatf.record.PickLocator.rankRequest(new java.io.ByteArrayInputStream(b), b.length, json);
        assertThat(r.status).isEqualTo(200);
        assertThat(om.writeValueAsString(r.body)).contains("\"verb\":\"type\"").contains("\"line\":\"type \\\"\\\" testid@q\"");
        b = "{\"cand\":[],\"kind\":\"input\"}".getBytes(StandardCharsets.UTF_8);
        assertThat(com.gatf.record.PickLocator.rankRequest(new java.io.ByteArrayInputStream(b), b.length, json).status).isEqualTo(400);
    }

    @Test
    void everyPickLineParsesOnSave() throws Exception {
        AcceptanceTestContext ctx = ctx();
        String[] locs = { "testid@email", "role@textbox[name=\"Email\"]", "label@\"First name\"", "id@country", "css@\"form > select\"" };
        StringBuilder sel = new StringBuilder("open chrome\ngoto http://127.0.0.1/\n");
        for (String l : locs) for (String v : new String[] { "type", "select", "click" }) sel.append(com.gatf.record.PickLocator.line(l, v)).append('\n');
        Files.write(tmp.resolve("tests/picks.sel"), sel.toString().getBytes(StandardCharsets.UTF_8));
        String code = Command.read(ctx.getResourceFile("picks.sel"), new ArrayList<String>(), ctx).javacode();
        assertThat(code).contains("picks.sel");
        assertThat(sel.toString()).contains("type \"\" testid@email", "select index@0 id@country", "click css@\"form > select\"");
    }

    @Test
    void aRunThatFailedOnlyBecauseTheBrowserClosedPrintsNoStack() {
        SeleniumTest.BrowserClosedException bc = new SeleniumTest.BrowserClosedException("Browser was closed during the run (line 5 in a.sel)",
                new NoSuchSessionException("invalid session id"));
        assertThat(new SeleniumTest.GatfRunTimeErrors(List.of(bc)).onlyBrowserClosed()).isTrue();
        assertThat(new SeleniumTest.GatfRunTimeErrors(List.of()).onlyBrowserClosed()).isFalse();
    }
}
