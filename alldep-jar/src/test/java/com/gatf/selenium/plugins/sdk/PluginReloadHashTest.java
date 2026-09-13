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
package com.gatf.selenium.plugins.sdk;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Δ181 (Δ139 carry): a plugin jar rebuilt with the same size and the same modification time (a reproducible build, a
 * {@code cp -p}, a coarse file-system clock) is reloaded, because the jar signature includes its content hash.
 */
class PluginReloadHashTest {

    @TempDir
    File tmp;

    /** Compiles a Greet plugin answering {@code word} and stores it uncompressed (so equal-length words give equal-size jars). */
    private byte[] jarBytes(String word) throws Exception {
        File src = new File(tmp, "src-" + word), out = new File(tmp, "out-" + word);
        new File(src, "acme").mkdirs();
        out.mkdirs();
        File java = new File(src, "acme/Greet.java");
        Files.write(java.toPath(), ("package acme;\n"
                + "import com.gatf.selenium.plugins.sdk.GatfStepPlugin;\n"
                + "public class Greet implements GatfStepPlugin {\n"
                + "  public String name() { return \"greet\"; }\n"
                + "  public Object execute(Call c) { return \"" + word + "\"; }\n"
                + "}\n").getBytes(StandardCharsets.UTF_8));
        String sdk = new File(GatfStepPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI()).getPath();
        JavaCompiler javac = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, javac.run(null, null, null, "-cp", sdk, "-d", out.getPath(), java.getPath()));
        java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
        try (ZipOutputStream zo = new ZipOutputStream(bo)) {
            stored(zo, "acme/Greet.class", Files.readAllBytes(new File(out, "acme/Greet.class").toPath()));
            stored(zo, "META-INF/services/" + GatfStepPlugin.class.getName(), "acme.Greet\n".getBytes(StandardCharsets.UTF_8));
        }
        return bo.toByteArray();
    }

    private static void stored(ZipOutputStream zo, String name, byte[] data) throws Exception {
        ZipEntry e = new ZipEntry(name);
        e.setMethod(ZipEntry.STORED);
        e.setSize(data.length);
        e.setCompressedSize(data.length);
        CRC32 crc = new CRC32();
        crc.update(data);
        e.setCrc(crc.getValue());
        e.setTime(0L);
        zo.putNextEntry(e);
        zo.write(data);
        zo.closeEntry();
    }

    private static Object call() throws Exception {
        return PluginRegistry.get("greet").execute(new GatfStepPlugin.Call("greet", new ArrayList<Object>(), null, 0, null));
    }

    @Test
    void aJarRebuiltWithTheSameSizeAndMtimeIsReloaded() throws Exception {
        File plugins = new File(tmp, "plugins");
        plugins.mkdirs();
        File jar = new File(plugins, "acme.jar");
        byte[] v1 = jarBytes("Hello"), v2 = jarBytes("Hullo");
        assertEquals(v1.length, v2.length, "the two builds must have the same size for this test");

        try (FileOutputStream o = new FileOutputStream(jar)) { o.write(v1); }
        long mtime = 1_700_000_000_000L;
        assertTrue(jar.setLastModified(mtime));
        assertTrue(PluginRegistry.load(plugins, getClass().getClassLoader()));
        assertEquals("Hello", call());
        String sig1 = PluginRegistry.signature(plugins);

        try (FileOutputStream o = new FileOutputStream(jar)) { o.write(v2); }   // rebuilt in place
        assertTrue(jar.setLastModified(mtime));
        assertEquals(v1.length, jar.length());
        assertEquals(mtime, jar.lastModified());

        assertNotEquals(sig1, PluginRegistry.signature(plugins), "size + mtime are equal; only the content hash differs");
        assertTrue(PluginRegistry.load(plugins, getClass().getClassLoader()), "same size and mtime, new content: must reload");
        assertEquals("Hullo", call());
        assertFalse(PluginRegistry.load(plugins, getClass().getClassLoader()), "unchanged: no reload");
    }

    @Test
    void sha256IsTheFileHashAndAnUnreadableFileIsMarked() throws Exception {
        File f = new File(tmp, "x.jar");
        Files.write(f.toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", PluginRegistry.sha256(f));
        assertTrue(PluginRegistry.sha256(new File(tmp, "missing.jar")).startsWith("!"));
    }

    @Test
    void theHashIsCachedWhileTheFileIsUntouchedAndRecomputedAfterAWrite() throws Exception {
        File f = new File(tmp, "y.jar");
        Files.write(f.toPath(), "abc".getBytes(StandardCharsets.US_ASCII));
        org.junit.jupiter.api.Assumptions.assumeTrue(PluginRegistry.statKey(f) != null, "no unix:ctime here: every load hashes");
        String k1 = PluginRegistry.statKey(f);
        assertEquals(PluginRegistry.sha256(f), PluginRegistry.cachedSha256(f));
        assertEquals(k1, PluginRegistry.statKey(f), "reading does not change the key");
        long m = f.lastModified();
        Thread.sleep(20);
        Files.write(f.toPath(), "abd".getBytes(StandardCharsets.US_ASCII));   // same size
        assertTrue(f.setLastModified(m));                                      // same mtime
        assertNotEquals(k1, PluginRegistry.statKey(f), "the change time moved");
        assertEquals(PluginRegistry.sha256(f), PluginRegistry.cachedSha256(f), "a write is never served the old hash");
    }

    @AfterEach
    void closeLoader() {
        PluginRegistry.load(null, getClass().getClassLoader());   // closes the jar loader (Windows @TempDir cleanup)
    }
}
