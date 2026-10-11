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
package com.gatf.executor.dataprovider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.commons.codec.digest.DigestUtils;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ204: the stateful file provider's content hash closes the file it reads. */
class FileProviderHashTest {

    @TempDir Path root;

    static int openFds() {
        String[] l = new File("/proc/self/fd").list();
        return l == null ? -1 : l.length;
    }

    @Test
    void hashingManyTimesLeaksNoFileHandles() throws Exception {
        Assumptions.assumeTrue(openFds() > 0, "needs /proc/self/fd (Linux)");
        Files.createDirectories(root.resolve("tests"));
        Files.writeString(root.resolve("tests").resolve("users.csv"), "a,1\nb,2\n");
        GatfExecutorConfig cfg = new GatfExecutorConfig();
        cfg.setTestCasesBasePath(root.toString());
        cfg.setTestCaseDir("tests");
        AcceptanceTestContext ctx = new AcceptanceTestContext(cfg, getClass().getClassLoader());
        GatfTestDataProvider p = new GatfTestDataProvider();
        p.setProviderName("users");
        p.setProviderProperties("n,v");
        p.setArgs(new String[] { "users.csv", "csv" });
        String expected = DigestUtils.sha512Hex("a,1\nb,2\n");
        FileTestDataProvider f = new FileTestDataProvider();
        assertEquals(expected, f.getHash(p, ctx));
        int before = openFds();
        for (int i = 0; i < 300; i++) assertEquals(expected, f.getHash(p, ctx));
        int grown = openFds() - before;
        assertTrue(grown < 20, "300 hashes left " + grown + " file handles open");
    }
}
