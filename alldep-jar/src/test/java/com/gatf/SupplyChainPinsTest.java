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
package com.gatf;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

/**
 * Δ238: the dependency pins and exclusions in pom.xml hold on the resolved class path (the same resolution the shaded
 * jar is built from). Each check names the advisory or the breakage the pin prevents; see docs/security.md
 * "Known advisories".
 */
class SupplyChainPinsTest {

    @Test
    void bouncyCastleIsOneCopyOnTheFixedJdk18onLine() throws Exception {
        Class<?> provider = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider");
        String jar = provider.getProtectionDomain().getCodeSource().getLocation().getPath();
        assertTrue(jar.contains("bcprov-jdk18on"), jar);
        String version = (String) provider.getMethod("getVersionStr").invoke(provider.getConstructor().newInstance());
        assertTrue(atLeast(version, "1.85"), "BouncyCastle " + version + " < 1.85 (GHSA-9pwp-9qqc-pr26)");
        List<String> retired = new ArrayList<>();
        for (String e : System.getProperty("java.class.path").split(File.pathSeparator)) {
            if (e.contains("-jdk15on-")) retired.add(e);
        }
        assertTrue(retired.isEmpty(), "retired BouncyCastle jdk15on jars on the class path: " + retired);
    }

    @Test
    void smtpComesFromOneFixedAngusMail() throws Exception {
        String jar = Class.forName("org.eclipse.angus.mail.smtp.SMTPTransport").getProtectionDomain().getCodeSource()
            .getLocation().getPath();
        assertTrue(jar.contains("angus-mail-"), jar);
        String v = jar.replaceAll(".*angus-mail-([0-9.]+)\\.jar$", "$1");
        assertTrue(atLeast(v, "2.0.4"), "angus-mail " + v + " < 2.0.4 (GHSA-9342-92gg-6v29)");
        for (String e : System.getProperty("java.class.path").split(File.pathSeparator)) {
            assertFalse(e.replace('\\', '/').contains("/org/eclipse/angus/jakarta.mail/"), "second copy of the mail classes: " + e);
        }
    }

    @Test
    void saxonStaysOutAndJaxpUsesTheJdkTransformer() throws Exception {
        assertThrows(ClassNotFoundException.class, () -> Class.forName("net.sf.saxon.Configuration"));
        String tf = javax.xml.transform.TransformerFactory.newInstance().getClass().getName();
        assertTrue(tf.startsWith("com.sun.org.apache.xalan."), tf);
    }

    @Test
    void pdfBoxIsTheNewest20Line() throws Exception {
        String v = (String) Class.forName("org.apache.pdfbox.util.Version").getMethod("getVersion").invoke(null);
        assertNotNull(v);
        assertTrue(v.startsWith("2.0."), "tabula 1.0.5 needs PDFBox 2.0, got " + v);
        assertTrue(atLeast(v, "2.0.37"), v);
    }

    @Test
    void postgresDriverHasTheScramFix() throws Exception {
        String v = (String) Class.forName("org.postgresql.util.DriverInfo").getField("DRIVER_VERSION").get(null);
        assertTrue(atLeast(v, "42.7.11"), "pgjdbc " + v + " < 42.7.11 (GHSA-98qh-xjc8-98pq)");
    }

    @Test
    void junitPlatformLauncherMatchesTheEngine() throws Exception {
        // groovy-test-junit5 brings its own launcher; one older than the engine fails test discovery
        String launcher = implVersion("org.junit.platform.launcher.core.LauncherFactory");
        String engine = implVersion("org.junit.platform.engine.TestEngine");
        assertNotNull(launcher);
        assertEquals(engine, launcher);
    }

    @Test
    void versionCompareIsNumeric() {
        assertTrue(atLeast("1.87", "1.85"));
        assertTrue(atLeast("2.0.37", "2.0.37"));
        assertTrue(atLeast("42.7.15", "42.7.11"));
        assertFalse(atLeast("2.0.9", "2.0.37"));
        assertFalse(atLeast("1.84", "1.85"));
        assertTrue(atLeast("1.85.1", "1.85"));
    }

    private static String implVersion(String cls) throws Exception {
        return Class.forName(cls).getPackage().getImplementationVersion();
    }

    /** Dotted numeric compare: {@code v >= min}. Non-digit suffixes ("-SNAPSHOT") are ignored. */
    static boolean atLeast(String v, String min) {
        String[] a = v.split("\\."), b = min.split("\\.");
        for (int i = 0; i < Math.max(a.length, b.length); i++) {
            int x = i < a.length ? num(a[i]) : 0, y = i < b.length ? num(b[i]) : 0;
            if (x != y) return x > y;
        }
        return true;
    }

    private static int num(String s) {
        String d = s.replaceAll("\\D.*", "");
        return d.isEmpty() ? 0 : Integer.parseInt(d);
    }
}
