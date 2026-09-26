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
package com.gatf.imports;

import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.fail;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Random;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ189: property/fuzz test — random and mutated input never makes an importer throw anything but a documented
 * {@link ImportException} (a rejected input, not flagged internal), never hangs, and every result it returns is
 * consistent (fidelity adds up, a seleasy file for playwright, test cases for the API importers).
 *
 * <p>Seeded and deterministic: {@code -Dgatf.fuzz.seed=N} replays a run, {@code -Dgatf.fuzz.iterations=N} (default 250 per
 * seed file) runs longer. A failing input is written to {@code target/fuzz-failures/}.
 */
class ImportFuzzTest {

    private static final long SEED = Long.getLong("gatf.fuzz.seed", 189L);
    private static final int ITER = Integer.getInteger("gatf.fuzz.iterations", 250);
    private static final ObjectMapper OM = new ObjectMapper();

    /** type → seed files (the corpus plus the older fixtures). */
    private static final String[][] SEEDS = {
        { "postman", "corpus/postman/shop-v21.postman_collection.json", "corpus/postman/legacy-v20.postman_collection.json", "postman-demo.json", "postman-v1-gatf.json" },
        { "har", "corpus/har/chrome-shop.har", "corpus/har/firefox-docs.har", "recording.har" },
        { "curl", "corpus/curl/devtools.curl.txt", "corpus/curl/devtools-cmd.curl.txt" },
        { "jmeter", "corpus/jmeter/shop-load.jmx", "sample-plan.jmx" },
        { "playwright", "corpus/playwright/checkout.spec.ts", "corpus/playwright/imported-pages.spec.ts", "login.spec.ts" },
    };

    private static final String[] TOKENS = { "{", "}", "[", "]", "(", ")", "\"", "'", "`", "\\", "\\u", "${", "}}", "{{", "$", "#set(", "]]#",
        ",", ":", ";", "\n", "\r", " ", "\u0000", "=>", "async", "await", "page.", "expect(", "test(", "test.describe(", "class X {",
        "new ", "this.", ".locator(", ".getByRole(", "<hashTree>", "</hashTree>", "<HTTPSamplerProxy>", "<stringProp name=\"x\">", "<!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]>",
        "&e;", "curl ", " -H ", " -d @", " -F ", "^", "`\n", "\\\n", " --", "-X", "\"item\":", "\"request\":", "\"auth\":", "\"event\":",
        "\"log\":", "\"entries\":", "\"postData\":", "\"encoding\":\"base64\"", "null", "true", "-1", "1e999", "9999999999999999999", "/regex/g",
        "//", "/*", "*/", "﻿", "😀", "\uD800" };

    @Test
    void randomAndMutatedInputNeverThrowsUnchecked() throws Exception {
        Random rnd = new Random(SEED);
        int runs = 0;
        for (String[] s : SEEDS) {
            String type = s[0];
            for (int f = 1; f < s.length; f++) {
                String base = ImportCorpusTest.res(s[f]);
                for (int i = 0; i < ITER; i++) {
                    String input = mutate(base, type, rnd);
                    check(type, input, s[f] + "#" + i);
                    runs++;
                }
            }
            for (int i = 0; i < ITER / 5; i++) {            // pure noise
                check(type, noise(rnd), "noise#" + i);
                runs++;
            }
        }
        System.out.println("ImportFuzzTest: " + runs + " imports, seed " + SEED + ", no unchecked exception");
    }

    @Test
    void deepNestingAndHugeInputsAreRejectedNotCrashed() throws Exception {
        String deepJson = "[".repeat(20000) + "]".repeat(20000);
        check("postman", deepJson, "deep-json");
        check("har", "{\"log\":{\"entries\":" + deepJson + "}}", "deep-har");
        check("jmeter", "<jmeterTestPlan>" + "<hashTree>".repeat(5000) + "</hashTree>".repeat(5000) + "</jmeterTestPlan>", "deep-xml");
        check("playwright", "test('t', async ({ page }) => {" + "(".repeat(20000) + ")".repeat(20000) + "});", "deep-parens");
        check("playwright", "test('t', async ({ page }) => {\n" + "  await page.locator('#a').click();\n".repeat(5000) + "});", "long-test");
        check("curl", "curl " + "'".repeat(1) + "x".repeat(200000), "unterminated-quote");
        // a page-object method that calls itself
        check("playwright", "class P { constructor(page) { this.page = page; } async go() { await this.go(); } }\n"
                + "test('t', async ({ page }) => { const p = new P(page); await p.go(); });", "recursion");
    }

    private void check(String type, String input, String label) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> {
            try {
                ImportResult r = Importers.importSource(type, input, "fuzz", null, null, null);
                consistent(type, r, input, label);
            } catch (ImportException e) {
                if (e.internal) failWith(type, input, label, e);
            } catch (Throwable t) {
                failWith(type, input, label, t);
            }
        }, () -> { save(type, input, label); return type + " " + label + " hung (input saved)"; });
    }

    private void consistent(String type, ImportResult r, String input, String label) {
        String why = null;
        ImportResult.Fidelity f = r.fidelity;
        if (f == null) why = "no fidelity";
        else if (f.converted < 0 || f.converted + f.partial + f.skipped != f.requests) why = "fidelity does not add up: " + f.summary();
        else if (type.equals("playwright") && (r.content == null || !r.content.contains("open chrome"))) why = "no seleasy content";
        else if (!type.equals("playwright") && (r.testCases == null || r.testCases.isEmpty())) why = "returned without test cases";
        else if (type.equals("playwright")) {
            for (String line : r.content.split("\n")) {
                String t = line.trim();
                if (t.startsWith("//")) continue;
                // the only references the importer writes: ${baseUrl} and the credential variables it lists in variables
                String bare = t.replace("${baseUrl}", "").replaceAll("#\\[\\[.*?\\]\\]#", "");
                if (r.variables != null) for (String v : r.variables.keySet()) bare = bare.replace("${" + v + "}", "");
                if (bare.contains("$")) { why = "a '$' outside unparsed content: " + t; break; }
                if (t.matches("(?s).*[\\x00-\\x08\\x0b\\x0c\\x0e-\\x1f\\u2028\\u2029].*")) { why = "a control character in a step: " + t; break; }
            }
        }
        if (why != null) failWith(type, input, label, new AssertionError(why));
    }

    private void failWith(String type, String input, String label, Throwable t) {
        save(type, input, label);
        fail(type + " import of " + label + " (seed " + SEED + "): " + t, t);
    }

    private static void save(String type, String input, String label) {
        try {
            Path d = Path.of("target", "fuzz-failures");
            Files.createDirectories(d);
            Files.writeString(d.resolve(type + "-" + label.replaceAll("[^A-Za-z0-9#.-]", "_") + ".txt"), input, StandardCharsets.UTF_8);
        } catch (Exception ignore) {
            // best effort
        }
    }

    // ------------------------------------------------------------------ mutators

    private static String mutate(String s, String type, Random rnd) {
        int ops = 1 + rnd.nextInt(4);
        String out = s;
        if ((type.equals("postman") || type.equals("har")) && rnd.nextInt(3) == 0) {
            String j = jsonMutate(out, rnd);
            if (j != null) out = j;
        }
        for (int k = 0; k < ops && !out.isEmpty(); k++) {
            int a = rnd.nextInt(out.length() + 1), b = Math.min(out.length(), a + rnd.nextInt(40));
            switch (rnd.nextInt(6)) {
                case 0: out = out.substring(0, a); break;                                                  // truncate
                case 1: out = out.substring(0, a) + out.substring(b); break;                               // delete
                case 2: out = out.substring(0, a) + out.substring(a, b) + out.substring(a); break;         // duplicate
                case 3: out = out.substring(0, a) + TOKENS[rnd.nextInt(TOKENS.length)] + out.substring(a); break;
                case 4: out = out.substring(0, a) + (char) rnd.nextInt(0x3000) + out.substring(Math.min(out.length(), a + 1)); break;
                default: {                                                                                  // swap two slices
                    int c = rnd.nextInt(out.length() + 1), d = Math.min(out.length(), c + rnd.nextInt(40));
                    if (b <= c) out = out.substring(0, a) + out.substring(c, d) + out.substring(b, c) + out.substring(a, b) + out.substring(d);
                }
            }
        }
        return out;
    }

    /** Replaces a random JSON node with a value of another type (type confusion: an object where a string was …). */
    private static String jsonMutate(String s, Random rnd) {
        try {
            JsonNode root = OM.readTree(s);
            List<JsonNode> containers = new ArrayList<JsonNode>();
            collect(root, containers);
            if (containers.isEmpty()) return null;
            for (int n = 0; n < 1 + rnd.nextInt(3); n++) {
                JsonNode c = containers.get(rnd.nextInt(containers.size()));
                JsonNode v = randomValue(rnd);
                if (c instanceof ObjectNode && c.size() > 0) {
                    List<String> keys = new ArrayList<String>();
                    c.fieldNames().forEachRemaining(keys::add);
                    ((ObjectNode) c).set(keys.get(rnd.nextInt(keys.size())), v);
                } else if (c instanceof ArrayNode && c.size() > 0) {
                    ((ArrayNode) c).set(rnd.nextInt(c.size()), v);
                }
            }
            return OM.writeValueAsString(root);
        } catch (Exception e) {
            return null;
        }
    }

    private static void collect(JsonNode n, List<JsonNode> out) {
        if (n.isContainerNode()) {
            out.add(n);
            for (Iterator<JsonNode> it = n.elements(); it.hasNext();) collect(it.next(), out);
        }
    }

    private static JsonNode randomValue(Random rnd) {
        JsonNodeFactory f = JsonNodeFactory.instance;
        switch (rnd.nextInt(7)) {
            case 0: return f.nullNode();
            case 1: return f.objectNode();
            case 2: return f.arrayNode().add("x").add(1);
            case 3: return f.numberNode(rnd.nextInt());
            case 4: return f.booleanNode(rnd.nextBoolean());
            case 5: return f.textNode(TOKENS[rnd.nextInt(TOKENS.length)]);
            default: return f.objectNode().put("type", "file").put("key", "k").set("value", f.objectNode());
        }
    }

    private static String noise(Random rnd) {
        StringBuilder b = new StringBuilder();
        int n = rnd.nextInt(400);
        for (int i = 0; i < n; i++) b.append(rnd.nextInt(3) == 0 ? TOKENS[rnd.nextInt(TOKENS.length)] : String.valueOf((char) (32 + rnd.nextInt(95))));
        return b.toString();
    }
}
