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

import java.util.Random;
import java.util.Set;
import java.util.TreeSet;

/**
 * Δ203: seeded seleasy scripts for the escaping fuzz ({@link TranspilerFuzzTest}, and the exporters' compile and
 * typecheck tests). Values follow seleasy's string rule: the text between the quotes goes into a Java string, so a
 * backslash starts a Java escape and a double quote is written \". VALID pieces keep to that rule (quotes, backslashes,
 * unicode and unicode escapes, $ / Velocity references, comment openers and closers); INVALID pieces break it (a bare ",
 * a lone or unknown backslash escape, a unicode escape for a line break). Comments and subtest names take any piece.
 */
public final class SelFuzz {

    static final String[] VALID = { "\\\\", "\\\"", "\\n", "\\t", "\\b", "\\r", "\\f", "\\u0041", "\\u00e9", "\\u002A/", "$", "$v{x}", "${y}",
            "$z", "#", "*/", "/*", "//", "é", "漢字", "😀", "%", "@", "{", "}", ";", "+", " ", "a", "Z", "1", "<<<", ">>>", "!k!", "&", "?", "<", ">",
            "[", "]", "(", ")", "\t" };
    static final String[] INVALID = { "\"", "\\", "\\@", "\\u000a", "\\u000d", "\\u", "\\x" };

    public static final class Script {
        public final String text;
        /** 1-based lines whose value breaks seleasy's string rule (a compile error there is the script's own). */
        public final Set<Integer> invalidLines = new TreeSet<Integer>();

        Script(String text) {
            this.text = text;
        }
    }

    private SelFuzz() {}

    static String value(Random r, boolean invalid) {
        StringBuilder b = new StringBuilder();
        int n = 1 + r.nextInt(6);
        int bad = invalid ? r.nextInt(n) : -1;
        for (int i = 0; i < n; i++) b.append(i == bad ? INVALID[r.nextInt(INVALID.length)] : VALID[r.nextInt(VALID.length)]);
        if (b.toString().trim().isEmpty()) b.append('a');   // a blank value (warn ' ') is a parse error by design, not a string-rule case
        return b.toString();
    }

    static String any(Random r) {
        return value(r, r.nextInt(3) == 0);
    }

    /** A script of 4-11 statements; with {@code invalid}, about one value in eight breaks the string rule. */
    public static Script script(long seed, boolean invalid) {
        Random r = new Random(seed);
        StringBuilder b = new StringBuilder("open chrome\ngoto http://127.0.0.1/\n");
        int line = 3;
        Set<Integer> bad = new TreeSet<Integer>();
        int n = 4 + r.nextInt(8);
        boolean afterVar = false;
        for (int i = 0; i < n; i++) {
            boolean inv = invalid && r.nextInt(8) == 0;
            String v = value(r, inv);
            String q = "'" + v + "'";
            String s;
            switch (r.nextInt(16)) {
                case 0: s = "type " + q + " id@q"; break;
                case 1: s = "fail " + q; break;
                case 2: s = "warn " + q; break;
                case 3: s = "// " + any(r); inv = false; break;
                case 4: s = "var v" + r.nextInt(9) + " " + q; break;
                case 5: s = "?? id@a text " + q; break;
                case 6: s = "click id@" + q; break;
                case 7: s = "execjs " + q; break;
                case 8: s = "subtest '" + any(r).replace("'", "") + "'\n{\nclick id@x\n}"; inv = false; break;
                case 9:   // a block comment right after a var is read as the var's raw value (Command.java, see TranspilerFuzzTest)
                    s = afterVar ? "// " + any(r) : "/* " + any(r).replace("*/", "") + "\nc " + any(r).replace("*/", "") + " */";
                    inv = false;
                    break;
                case 10: s = "select text@" + q + " id@s"; break;
                case 11: s = "jsvar j" + r.nextInt(9) + " " + q; break;
                case 12: s = "goto " + q; break;
                case 13: s = "sendkeys " + q + " id@q"; break;
                case 14: s = "pass " + q; break;
                default: s = "click css@'" + value(r, false) + "' // " + any(r); break;
            }
            afterVar = s.startsWith("var ");
            if (inv) bad.add(line);
            b.append(s).append('\n');
            line += s.split("\n", -1).length;
        }
        Script sc = new Script(b.toString());
        sc.invalidLines.addAll(bad);
        return sc;
    }
}
