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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.GatfPlugin;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;

/**
 * Δ240e (SpotBugs UL_UNRELEASED_LOCK): {@code executeTest} takes the handler's lock to run a case from the Reports
 * view (and from the seleasy {@code api} plugin, which calls it without the request handler's finally). An exception
 * inside the locked region (no context to run in, a .sel run that throws) left the lock held by that thread, so every
 * later run from another thread blocked for good. Both regions now release it in a finally.
 */
class GatfReportsHandlerLockTest {

    @TempDir Path root;

    /** A plugin whose context set-up and selenium run fail, as when no suite has been executed yet. */
    private static GatfPlugin failingPlugin() {
        return (GatfPlugin) Proxy.newProxyInstance(GatfPlugin.class.getClassLoader(), new Class<?>[] { GatfPlugin.class }, (p, m, a) -> {
            switch (m.getName()) {
                case "initilaizeContext": throw new IllegalStateException("no suite yet");
                case "doSeleniumTest": throw new IllegalStateException("selenium run failed");
                default: return null;
            }
        });
    }

    private GatfExecutorConfig config() throws Exception {
        Path tests = Files.createDirectories(root.resolve("tests"));
        TestCase tc = new TestCase();
        tc.setName("t1");
        tc.setUrl("/x");
        tc.setMethod("GET");
        Files.writeString(tests.resolve("cases.xml"), WorkflowContextHandler.XOM.writeValueAsString(List.of(tc)));
        Files.writeString(tests.resolve("flow.sel"), "open chrome\n");
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setTestCasesBasePath(root.toString());
        cfg.setTestCaseDir("tests");
        cfg.setOutFilesBasePath(root.toString());
        cfg.setOutFilesDir("out");
        return cfg;
    }

    private static ReentrantLock lockOf(GatfReportsHandler h) throws Exception {
        Field f = GatfReportsHandler.class.getDeclaredField("lock");
        f.setAccessible(true);
        return (ReentrantLock) f.get(h);
    }

    private static void assertReleased(ReentrantLock lock) throws Exception {
        assertThat(lock.isHeldByCurrentThread()).as("held by the calling thread after the exception").isFalse();
        // another thread (the next Reports request) can take it
        Boolean other = CompletableFuture.supplyAsync(() -> {
            try {
                boolean got = lock.tryLock(2, TimeUnit.SECONDS);
                if (got) lock.unlock();
                return got;
            } catch (InterruptedException e) {
                return false;
            }
        }).get(5, TimeUnit.SECONDS);
        assertThat(other).as("another thread can take the lock").isTrue();
    }

    @Test
    void anApiPlayThatThrowsReleasesTheLock() throws Exception {
        GatfReportsHandler h = new GatfReportsHandler(null, n -> failingPlugin());
        GatfExecutorConfig cfg = config();
        assertThatThrownBy(() -> h.executeTest(null, cfg, null, "playTest", "cases.xml", "t1", false, false, 0, true, 0, false, false, null))
                .hasMessageContaining("Please Execute the GATF Suite first");
        assertReleased(lockOf(h));
        // and twice in a row from the same thread does not stack holds
        assertThatThrownBy(() -> h.executeTest(null, cfg, null, "playTest", "cases.xml", "t1", false, false, 0, true, 0, false, false, null));
        assertThat(lockOf(h).getHoldCount()).isZero();
    }

    @Test
    void aSelRunThatThrowsReleasesTheLock() throws Exception {
        GatfReportsHandler h = new GatfReportsHandler(null, n -> failingPlugin());
        GatfExecutorConfig cfg = config();
        assertThatThrownBy(() -> h.executeTest(null, cfg, null, "playTest", "flow.sel", "-", false, false, 0, true, 0, false, false, null))
                .isInstanceOf(Exception.class);
        assertReleased(lockOf(h));
    }
}
