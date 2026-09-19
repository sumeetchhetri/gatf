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
package com.gatf.secret;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ174: the global redactor (R1). */
class RedactorTest {

    static final String PW = "Vault-Pa55word-0123456789xyz";

    @BeforeEach
    @AfterEach
    void reset() {
        Redactor.clear();
    }

    /** True if {@code text} holds {@code v} or any 12-char slice of it. */
    static boolean leaks(String text, String v) {
        if (text.contains(v)) return true;
        for (int i = 0; i + Redactor.SLICE <= v.length(); i++) if (text.contains(v.substring(i, i + Redactor.SLICE))) return true;
        return false;
    }

    @Test
    void nothingRegisteredMeansNothingChanges() {
        String s = "a " + PW + " b";
        assertFalse(Redactor.active());
        assertSame(s, Redactor.mask(s));
        assertSame(s, Redactor.maskJson(s));
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        assertSame(b, Redactor.maskBytes(b, false));
        assertSame(System.out, Redactor.guard(System.out));
    }

    @Test
    void wholeValueAndSlicesAreMasked() {
        assertTrue(Redactor.register(PW));
        assertEquals("pw=*** end", Redactor.mask("pw=" + PW + " end"));
        // a truncated echo (first 15 chars) and a tail are still hidden
        String partial = "echo " + PW.substring(0, 15) + " | tail " + PW.substring(PW.length() - 13);
        assertFalse(leaks(Redactor.mask(partial), PW.substring(0, 12)));
        assertEquals("echo *** | tail ***", Redactor.mask(partial));
    }

    @Test
    void shortValuesAreRefusedAndFlagged() {
        assertFalse(Redactor.register("abc"));
        assertTrue(Redactor.tooShortSeen());
        assertFalse(Redactor.active());
        assertFalse(Redactor.register(null));
        assertFalse(Redactor.register("   "));
        assertTrue(Redactor.register("abcd"));
        assertEquals("x *** y", Redactor.mask("x abcd y"));
    }

    @Test
    void urlEncodedFormIsMasked() {
        String v = "p@ss word/with+plus&amp=1";
        Redactor.register(v);
        String q = "https://h/x?pw=" + URLEncoder.encode(v, StandardCharsets.UTF_8);
        assertFalse(leaks(Redactor.mask(q), URLEncoder.encode(v, StandardCharsets.UTF_8)));
        assertFalse(Redactor.mask(q).contains("with"));
    }

    @Test
    void maskedJsonStillParsesForAwkwardValues() throws Exception {
        ObjectMapper om = new ObjectMapper();
        String[] values = { "quote\"in-the-middle-0123456789", "back\\slash\\path-0123456789", "line\nbreak\ttab-0123456789",
                "trailing-backslash-0123456789\\", "\"starts-with-quote-0123456789", "ünïcödé-sécret-0123456789" };
        for (String v : values) {
            Redactor.clear();
            Redactor.register(v);
            String json = om.writeValueAsString(java.util.Map.of("h", java.util.Map.of("X-Key", v), "url", "https://x/?k=" + v,
                    "msg", "\\n prefix " + v + " suffix\\"));
            String masked = Redactor.maskJson(json);
            JsonNode n = om.readTree(masked); // must still parse
            assertFalse(leaks(n.toString(), v), "leak for " + v + ": " + masked);
            for (int i = 0; i + Redactor.SLICE <= v.length(); i++) {
                String slice = v.substring(i, i + Redactor.SLICE);
                assertFalse(n.path("h").path("X-Key").asText().contains(slice), v);
            }
        }
    }

    @Test
    void maskJsonNeverSplitsAnEscape() throws Exception {
        // the value starts right where a JSON escape ends: "\n" followed by the value's own leading 'n'
        String v = "nnnnnnnnnnnnnnnn-secret";
        Redactor.register(v);
        String json = new ObjectMapper().writeValueAsString(java.util.Map.of("a", "x\n" + v));
        String masked = Redactor.maskJson(json);
        new ObjectMapper().readTree(masked);
        assertFalse(masked.contains("secret"), masked);
    }

    @Test
    void bytesAreMaskedWithoutTouchingBinary() {
        String v = "ünïcödé-sécret-0123456789";
        Redactor.register(v);
        byte[] bin = new byte[256];
        for (int i = 0; i < bin.length; i++) bin[i] = (byte) i;
        assertArrayEquals(bin, Redactor.maskBytes(bin.clone(), false));
        byte[] text = ("<p>" + v + "</p>").getBytes(StandardCharsets.UTF_8);
        assertEquals("<p>***</p>", new String(Redactor.maskBytes(text, false), StandardCharsets.UTF_8));
    }

    @Test
    void guardMasksPrintStreams() {
        Redactor.register(PW);
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        PrintStream raw = new PrintStream(cap, true, StandardCharsets.UTF_8);
        PrintStream g = Redactor.guard(raw);
        assertSame(g, Redactor.guard(raw));
        g.println("typed " + PW);
        g.print("no newline " + PW);
        g.flush();
        g.printf("%s%n", PW.substring(3, 20));
        String out = cap.toString(StandardCharsets.UTF_8);
        assertFalse(leaks(out, PW), out);
        assertTrue(out.contains("typed ***"), out);
    }

    @Test
    void registerIsIdempotentAndFiresFirstHookOnce() {
        int[] n = { 0 };
        Redactor.onFirstRegister(() -> n[0]++);
        Redactor.register(PW);
        Redactor.register(PW);
        Redactor.register(PW + "-other");
        assertEquals(1, n[0]);
    }

    /** Verifier B3 + round 2: JSON stays valid, coincidences in numbers stay, and nothing that is the value leaks. */
    @Test
    void maskJsonIsTokenAware() throws Exception {
        ObjectMapper om = new ObjectMapper();
        Redactor.register("4821");
        Redactor.register("true");
        Redactor.register("123456789012");
        String json = "{\"wait\":14821.5,\"ok\":true,\"pin\":\"pin 4821\",\"4821\":1,\"acct\":123456789012,"
                + "\"h\":[{\"name\":\"X\",\"value\":\"true\"}]}\n{\"n\":4821}";
        String masked = Redactor.maskJson(json);
        for (String line : masked.split("\n")) om.readTree(line);
        JsonNode n = om.readTree(masked.split("\n")[0]);
        assertEquals(14821.5, n.get("wait").asDouble(), "part of a number is a coincidence");
        assertTrue(n.get("ok").asBoolean(), "literals are never masked");
        assertEquals("pin ***", n.get("pin").asText());
        assertTrue(n.has("***"), "a key that is the value is masked: " + masked);
        assertEquals("***", n.get("acct").asText(), "a number that is the value becomes a string");
        assertEquals("***", n.get("h").get(0).get("value").asText());
        assertEquals("X", n.get("h").get(0).get("name").asText());
        assertEquals("***", om.readTree(masked.split("\n")[1]).get("n").asText());
        // round 3: a signed value, and a 6+ digit value inside a longer number, are masked as whole tokens
        String nums = Redactor.maskJson("{\"a\":-123456789012,\"b\":91234567890123,\"c\":-4821}");
        JsonNode m = om.readTree(nums);
        assertEquals("***", m.get("a").asText());
        assertEquals("***", m.get("b").asText());
        assertEquals("***", m.get("c").asText());
    }

    /** Round 2: text in a .json/.ndjson that is not JSON still never leaks. */
    @Test
    void maskJsonFallsBackToPlainForNonJson() {
        Redactor.register(PW);
        assertEquals("token=***", Redactor.maskJson("token=" + PW));
        assertEquals("{'k':'***'}", Redactor.maskJson("{'k':'" + PW + "'}"));
        Redactor.register("Pa\\ss12");
        assertEquals("note: password is \"***\" here", Redactor.maskJson("note: password is \"Pa\\ss12\" here"));
        // a value with a backslash in real JSON stays valid JSON
        assertEquals("{\"k\":\"***\"}", Redactor.maskJson("{\"k\":\"Pa\\\\ss12\"}"));
        String nd = "{\"a\":\"trunc\n{\"k\":\"" + PW + "\"}\n";
        assertFalse(leaks(Redactor.maskJson(nd), PW), Redactor.maskJson(nd));
        byte[] b = ("{\"k\":\"" + PW + "\"} " + PW).getBytes(StandardCharsets.UTF_8);
        assertFalse(leaks(new String(Redactor.maskBytes(b, true), StandardCharsets.UTF_8), PW));
    }

    /** Verifier M2: HTML/XML-escaped, shell-quoted and JSON-in-JSON forms are masked. */
    @Test
    void encodedFormsAreMasked() throws Exception {
        String v = "p&ss<w>rd'q\"x";
        Redactor.register(v);
        assertEquals("<td>***</td>", Redactor.mask("<td>p&amp;ss&lt;w&gt;rd&#39;q&quot;x</td>"));
        assertEquals("<f m=\"***\"/>", Redactor.mask("<f m=\"p&amp;ss&lt;w&gt;rd&apos;q&quot;x\"/>"));
        assertEquals("curl -H $'X-P: ***'", Redactor.mask("curl -H $'X-P: p&ss<w>rd\\'q\"x'"));
        String inner = new ObjectMapper().writeValueAsString(java.util.Map.of("pw", v));
        String outer = new ObjectMapper().writeValueAsString(java.util.Map.of("postData", java.util.Map.of("text", inner)));
        String m = Redactor.maskJson(outer);
        new ObjectMapper().readTree(m);
        assertFalse(m.contains("ss<w>rd") || m.contains("ss\\u003cw"), m);
        assertFalse(new ObjectMapper().readTree(m).path("postData").path("text").asText().contains("rd'q"), m);
    }

    /** Verifier minor: a value printed in two pieces without a newline is still masked whole. */
    @Test
    void guardHoldsPartialLinesUntilNewlineOrFlush() {
        Redactor.register(PW);
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        PrintStream g = Redactor.guard(new PrintStream(cap, true, StandardCharsets.UTF_8));
        g.print(PW.substring(0, 10));
        g.print(PW.substring(10));
        assertEquals("", cap.toString(StandardCharsets.UTF_8));
        g.println();
        assertEquals("***" + System.lineSeparator(), cap.toString(StandardCharsets.UTF_8));
    }
}
