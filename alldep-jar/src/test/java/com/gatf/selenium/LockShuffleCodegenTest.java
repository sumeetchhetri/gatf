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
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.openqa.selenium.SearchContext;
import org.openqa.selenium.WebDriver;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.logging.LoggingPreferences;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.order.RunOrder;

/** Δ236: `@lock` codegen and the runtime lock around scripts and subtests; `--shuffle` over top-level `@call` runs. */
class LockShuffleCodegenTest {

    @TempDir
    Path tmp;

    @AfterEach
    void noShuffle() {
        RunOrder.set(null);
    }

    private String gen(String sel) throws Exception {
        Files.createDirectories(tmp.resolve("tests"));
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), tmp.resolve("gatf-config.xml"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        Files.write(tmp.resolve("tests/t.sel"), sel.getBytes(StandardCharsets.UTF_8));
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        AcceptanceTestContext ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        File f = ctx.getResourceFile("t.sel");
        try {
            return Command.read(f, new ArrayList<String>(), ctx).javacode();
        } catch (GatfSelCodeParseError e) {
            StringBuilder m = new StringBuilder();
            for (GatfSelCodeParseError x : e.getAllErrors()) {
                m.append(x.getMessage()).append(x.getCause() != null ? " / " + x.getCause().getMessage() : "").append('\n');
            }
            throw new IllegalStateException(m.length() > 0 ? m.toString() : String.valueOf(e.getMessage()), e);
        }
    }

    private static final String SUBTESTS = "subtest \"alpha\"\n{\n    ?? css@\"body\"\n}\nsubtest \"beta\"\n{\n    ?? css@\"body\"\n}\n"
            + "subtest \"gamma\"\n{\n    ?? css@\"body\"\n}\nsubtest \"delta\"\n{\n    ?? css@\"body\"\n}\n";

    @Test
    void scriptAndSubtestLocksBecomeClassMethodsThatCompile() throws Exception {
        String code = gen("open chrome\n@lock db\n?? css@\"body\"\n@call \"pay\"\nsubtest \"pay\"\n{\n    @lock payments, mail\n    ?? css@\"body\"\n}\n");
        assertThat(code).contains("public String[] __locks__() {\nreturn new String[] {\"db\"};\n}");
        assertThat(code).containsPattern("case \"__st__\\d+\": return new String\\[\\] \\{\"mail\", \"payments\"\\};");
        assertThat(DocsDriftTest.compile(code, Files.createTempDirectory(tmp, "javac"))).as("generated Java compiles").isNull();
    }

    @Test
    void aScriptWithoutLocksGeneratesNoLockMethods() throws Exception {
        String code = gen("open chrome\n?? css@\"body\"\n");
        assertThat(code).doesNotContain("__locks__").doesNotContain("__subtest_locks__");
    }

    @Test
    void lockOutsideScriptOrSubtestLevelIsAParseError() {
        assertThatThrownBy(() -> gen("open chrome\nif ?? css@\"body\"\n{\n    @lock db\n}\n"))
                .hasStackTraceContaining("`@lock` goes at script level or directly inside a subtest");
        assertThatThrownBy(() -> gen("open chrome\n@call \"f\"\nfunc \"f\"\n{\n    @lock db\n    ?? css@\"body\"\n}\n"))
                .hasStackTraceContaining("`@lock` goes at script level or directly inside a subtest");
        assertThatThrownBy(() -> gen("open chrome\n@lock bad/name\n")).hasStackTraceContaining("Invalid lock name");
    }

    private static List<String> callOrder(String code) {
        List<String> out = new ArrayList<String>();
        Matcher m = Pattern.compile("___invoke_sub_test_dyn___\\(getClass\\(\\), \"__st__\\d+\", \"(\\w+)( \\(\\d+\\))?\"").matcher(code);
        while (m.find()) out.add(m.group(1));
        return out;
    }

    @Test
    void shufflePermutesAdjacentTopLevelCallsOnlyUnderASeed() throws Exception {
        String sel = "open chrome\n@call \"alpha\"\n@call \"beta\"\n@call \"gamma\"\n@call \"delta\"\n" + SUBTESTS;
        String plain = gen(sel);
        assertThat(callOrder(plain)).containsExactly("alpha", "beta", "gamma", "delta");
        RunOrder.set(7L);
        String s1 = gen(sel), s2 = gen(sel);
        assertThat(callOrder(s1)).isEqualTo(callOrder(s2)).containsExactlyInAnyOrder("alpha", "beta", "gamma", "delta");
        boolean moved = false;
        for (long seed = 1; seed <= 10 && !moved; seed++) {
            RunOrder.set(seed);
            moved = !callOrder(gen(sel)).equals(callOrder(plain));
        }
        assertThat(moved).isTrue();
        assertThat(DocsDriftTest.compile(s1, Files.createTempDirectory(tmp, "javac"))).isNull();
    }

    @Test
    void aStatementBetweenCallsIsABarrier() throws Exception {
        String sel = "open chrome\n@call \"alpha\"\n?? css@\"body\"\n@call \"beta\"\n" + SUBTESTS;
        for (long seed = 1; seed <= 10; seed++) {
            RunOrder.set(seed);
            assertThat(callOrder(gen(sel))).containsExactly("alpha", "beta");
        }
    }

    /** A toy generated class: one subtest method, locked like `@lock db` inside it would make it. */
    static class Toy extends SeleniumTest {
        final AtomicInteger inside = new AtomicInteger(), max = new AtomicInteger();
        final String[] scriptLocks;

        Toy(String[] scriptLocks) {
            super(null, null, 0);
            this.scriptLocks = scriptLocks;
        }

        public String[] __locks__() {
            return scriptLocks;
        }

        protected String[] __subtest_locks__(String st) {
            return "__st__1".equals(st) ? new String[] { "db" } : null;
        }

        public List<WebElement> __st__1(String n, WebDriver a, WebDriver b, SearchContext c, LoggingPreferences l) throws Exception {
            max.accumulateAndGet(inside.incrementAndGet(), Math::max);
            Thread.sleep(20);
            inside.decrementAndGet();
            return Collections.emptyList();
        }

        public List<WebElement> __st__2(String n, WebDriver a, WebDriver b, SearchContext c, LoggingPreferences l) {
            return Collections.emptyList();
        }

        public void close() {
        }

        public SeleniumTest copy(AcceptanceTestContext ctx, int index) {
            return this;
        }

        public List<SeleniumTestSession> execute(LoggingPreferences lp, String outPath) {
            return Collections.emptyList();
        }
    }

    private static Object run(Toy toy, String st, String name) throws Exception {
        try {
            return toy.___invoke_sub_test_dyn___(Toy.class, st, name, null, null, null, null);
        } catch (Exception | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new RuntimeException(t);
        }
    }

    @Test
    void aLockedSubtestNeverRunsTwiceAtOnceOnFourWorkers() throws Exception {
        Toy toy = new Toy(null);
        ExecutorService pool = Executors.newFixedThreadPool(4);
        List<Future<?>> fs = new ArrayList<Future<?>>();
        for (int i = 0; i < 8; i++) {
            fs.add(pool.submit(() -> {
                run(toy, "__st__1", "pay");
                run(toy, "__st__2", "free");
                return null;
            }));
        }
        for (Future<?> f : fs) f.get(30, TimeUnit.SECONDS);
        pool.shutdown();
        assertThat(toy.max.get()).isEqualTo(1);
    }

    @Test
    void aScriptHoldingTheLockDoesNotBlockItsOwnSubtestOnAnotherThread() throws Exception {
        Toy toy = new Toy(new String[] { "db" });
        try (com.gatf.order.TestLocks.Held h = toy.lockScript()) {
            assertThat(h.names()).containsExactly("db");
            ExecutorService ctx = Executors.newSingleThreadExecutor();   // a browser-context thread of the same script
            try {
                ctx.submit(() -> run(toy, "__st__1", "pay")).get(5, TimeUnit.SECONDS);
            } finally {
                ctx.shutdown();
            }
        }
        assertThat(new Toy(null).lockScript()).isSameAs(com.gatf.order.TestLocks.NONE);
    }
    @Test
    void aSubtestOnAnotherThreadMustStillFollowItsScriptsLockOrder() throws Exception {
        Toy toy = new Toy(new String[] { "e" });   // script holds "e"; the subtest asks for "db", which sorts before it
        try (com.gatf.order.TestLocks.Held h = toy.lockScript()) {
            ExecutorService ctx = Executors.newSingleThreadExecutor();
            try {
                org.assertj.core.api.Assertions.assertThatThrownBy(() -> {
                    try {
                        ctx.submit(() -> run(toy, "__st__1", "pay")).get(5, TimeUnit.SECONDS);
                    } catch (java.util.concurrent.ExecutionException e) {
                        throw e.getCause();
                    }
                }).isInstanceOf(IllegalStateException.class).hasMessageContaining("nested locks must be taken in name order");
            } finally {
                ctx.shutdown();
            }
        }
    }
    @Test
    void aScriptWhoseLocksCannotBeTakenGetsAFailedResultInsteadOfVanishing() throws Exception {
        Toy toy = new Toy(new String[] { "lease-broken" });
        com.gatf.order.TestLocks.Lease prev = com.gatf.order.TestLocks.useLease(new com.gatf.order.TestLocks.Lease() {
            public void acquire(String name) { throw new java.io.UncheckedIOException(new java.io.IOException("coordinator stream closed")); }
            public void release(String name) { }
        });
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(toy::lockScript).isInstanceOf(SeleniumTest.FailureException.class)
                    .hasMessageContaining("Could not take the script's test locks");
        } finally {
            com.gatf.order.TestLocks.useLease(prev);
        }
        List<SeleniumTestSession> sessions = toy.get__sessions__();
        assertThat(sessions).hasSize(1);
        SeleniumTest.SeleniumTestResult r = sessions.get(0).getResult().values().iterator().next().getResult();
        assertThat(r.isStatus()).isFalse();
        assertThat(String.valueOf(r.cause)).contains("coordinator stream closed");
    }
}
