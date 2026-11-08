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
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import javax.tools.JavaCompiler;
import javax.tools.ToolProvider;

import org.junit.jupiter.api.Test;

/**
 * Δ233: `open chrome|firefox|edge` emit one argv entry per switch, quote-aware. The emitted expression is compiled and
 * run, so escaping is checked by javac, not by string matching.
 */
class DriverInitCodegenArgsTest {

    static final String[] CHROME = { "--ignore-certificate-errors", "--remote-allow-origins=*" };

    private static String block(String key, String args) {
        SeleniumDriverConfig cfg = new SeleniumDriverConfig();
        cfg.setName(key);
        cfg.setArguments(args);
        cfg.setCapabilities(new java.util.LinkedHashMap<String, String>());
        StringBuilder b = new StringBuilder();
        DriverInitCodegen.append(b, cfg, "http://127.0.0.1:4444", new Object[]{"open " + key, 1, new File("t.sel"), "", null, ""});
        return b.toString();
    }

    /** The argument of the (single) {@code ___dc___.addArguments(...)} line, or null. */
    private static String argvOf(String block) {
        for (String l : block.split("\n")) {
            if (l.startsWith("___dc___.addArguments(") && l.endsWith(");")) return l.substring("___dc___.addArguments(".length(), l.length() - 2);
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    static List<String> eval(String expr) throws Exception {
        Path dir = Files.createTempDirectory("gatf233");
        String src = "public class Argv233 { public static java.util.List<String> argv() { return " + expr + "; } }";
        Files.write(dir.resolve("Argv233.java"), src.getBytes(StandardCharsets.UTF_8));
        JavaCompiler jc = ToolProvider.getSystemJavaCompiler();
        assertEquals(0, jc.run(null, null, null, "-proc:none", "-d", dir.toString(), dir.resolve("Argv233.java").toString()), src);
        try (URLClassLoader cl = new URLClassLoader(new URL[]{ dir.toUri().toURL() }, null)) {
            return (List<String>) cl.loadClass("Argv233").getMethod("argv").invoke(null);
        }
    }

    @Test
    void quoteFreeArgumentsEmitExactlyWhatTheyDid() {
        // the line in every codegen golden: unchanged
        assertTrue(block("chrome", null).contains("___dc___.addArguments(java.util.Arrays.asList(\" --ignore-certificate-errors --remote-allow-origins=*\".trim().split(\"\\\\s+\")));\n"));
        String s = "--headless=new --window-size=1280,800";
        assertEquals("java.util.Arrays.asList(\"" + Command.esc(Command.withManagedArgs(s, CHROME)) + "\".trim().split(\"\\\\s+\"))",
                argvOf(block("chrome", s)));
        assertEquals(DriverInitCodegen.argvExpr(s, s), argvOf(block("firefox", s)));
    }

    @Test
    void quotedValueReachesTheBrowserAsOneSwitch() throws Exception {
        assertEquals(Arrays.asList("--a", "--b=x y", "--ignore-certificate-errors", "--remote-allow-origins=*"),
                eval(argvOf(block("chrome", "--a --b=\"x y\""))));
        assertEquals(Arrays.asList("--a", "--b=x y", "--ignore-certificate-errors", "--remote-allow-origins=*", "--disable-dev-shm-usage", "--no-sandbox"),
                eval(argvOf(block("chrome-hdl", "--a --b='x y' --no-sandbox"))));
        assertEquals(Arrays.asList("-profile", "/tmp/my profile"), eval(argvOf(block("firefox", "-profile '/tmp/my profile'"))));
        assertEquals(Arrays.asList("--a", "--b=x y", "--disable-dev-shm-usage"), eval(argvOf(block("firefox-dkr", "--a --b=\"x y\""))));
    }

    @Test
    void edgeAppliesItsArguments() throws Exception {
        assertEquals(null, argvOf(block("edge", null)), "no arguments: no line (output unchanged)");
        assertEquals(Arrays.asList("--inprivate", "--lang=en-US"), eval(argvOf(block("edge", " --inprivate  --lang=en-US "))));
        assertEquals(Arrays.asList("--user-agent=GATF 233 agent"), eval(argvOf(block("edge-dkr", "--user-agent=\"GATF 233 agent\""))));
    }

    @Test
    void lineBreaksCompile() throws Exception {
        // verifier round 1 (MAJOR): esc() leaves CR/LF raw, so a multi-line edge config or a quoted line break broke javac
        assertEquals(Arrays.asList("--a", "--b"), eval(argvOf(block("edge", "\n --a\r\n --b\n"))));
        assertEquals(Arrays.asList("--a=x\ny", "--ignore-certificate-errors", "--remote-allow-origins=*"), eval(argvOf(block("chrome", "--a=\"x\ny\""))));
        assertEquals(Arrays.asList("--a", "--b"), eval(argvOf(block("firefox", "--a\n--b"))));
    }

    @Test
    void apostropheInAQuoteFreeConfigKeepsTheOldOutput() {
        String s = "--lang=en --user-agent=Bob's --headless=new";
        assertEquals("java.util.Arrays.asList(\"" + Command.esc(Command.withManagedArgs(s, CHROME)) + "\".trim().split(\"\\\\s+\"))",
                argvOf(block("chrome", s)));
    }

    @Test
    void argumentsCannotEscapeTheStringLiteral() throws Exception {
        String evil = "'--x=\"); System.exit(233); //' \"--y=\\\\u0022\" '--z=a\\' '\\\"'";
        List<String> argv = eval(argvOf(block("chrome", evil)));
        // the values stay data (javac compiled one literal per switch). Command.esc keeps a pre-escaped \" as a quote, so
        // a switch that is exactly backslash+quote arrives as a quote (esc's documented behaviour, never an escape)
        assertEquals(Arrays.asList("--x=\"); System.exit(233); //", "--y=\\\\u0022", "--z=a\\", "\"",
                "--ignore-certificate-errors", "--remote-allow-origins=*"), argv);
    }
}
