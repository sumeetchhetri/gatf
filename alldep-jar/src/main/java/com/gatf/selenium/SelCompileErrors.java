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

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ163n (bug 3): maps a line of the transpiled Java back to the .sel line that produced it, via the
 * {@code GATF_LINE@<file>:<n>} / {@code GATF_ST_LINE@} / {@code GATF_OP_LINE@} markers Command emits before each
 * statement. ECJ errors were only printed (the editor got "Unable to compile seleasy script" with no line); with this
 * they become ordinary parse errors on the .sel line. Pure: no compiler or Selenium types.
 */
public final class SelCompileErrors {

    private SelCompileErrors() {
    }

    static final Pattern MARKER = Pattern.compile("/\\*GATF_(?:ST_|OP_)?LINE@(.*?):(\\d+)\\*/");

    /** {absolute .sel file, .sel line} for 1-based {@code javaLine}, or null when no marker precedes it. */
    public static Object[] selLineFor(List<String> javaLines, long javaLine) {
        if (javaLines == null || javaLine < 1) return null;
        for (int i = (int) Math.min(javaLine, javaLines.size()) - 1; i >= 0; i--) {
            String l = javaLines.get(i);
            Matcher m = MARKER.matcher(l);
            Object[] last = null;
            while (m.find()) {
                // Command writes the path through esc(): a Windows path arrives with doubled backslashes
                last = new Object[] { Command.markerPathDecode(m.group(1)).replace("\\\\", "\\"), Integer.parseInt(m.group(2)) };
            }
            if (last != null) return last;
        }
        return null;
    }

    /** The compiler's text for a diagnostic mapped to a .sel line (Δ163p: shown under the editor's "details" toggle). */
    public static String message(String javacMessage, long javaLine) {
        String m = javacMessage == null ? "" : javacMessage.trim();
        return "Java compile error: " + m + " (generated line " + javaLine + ")";
    }

    private static final Pattern SYMBOL = Pattern.compile("symbol:\\s*(?:variable|method|class)\\s+([\\w$]+)");
    private static final Pattern TYPES = Pattern.compile("incompatible types: (.+?) cannot be converted to (.+)");
    private static final Pattern DEFINED = Pattern.compile("variable ([\\w$]+) is already defined");
    private static final Pattern PKG = Pattern.compile("\\b(?:[a-z_$][\\w$]*\\.)+(?=[A-Z_$])");

    /** java.lang.String -> String, java.util.List<java.lang.String> -> List<String> */
    static String simple(String type) {
        return type == null ? "" : PKG.matcher(type.trim()).replaceAll("");
    }

    private static final Pattern UNREPORTED = Pattern.compile("unreported exception ([\\w.$]+)");

    /**
     * Δ163p (bug 6): a plain seleasy message for the javac errors of ONE .sel line (several javac errors on one step are
     * one problem to the user). The most specific message wins; the raw javac text goes under "details".
     */
    public static String plain(List<String> javacMessages) {
        String best = null;
        int bestRank = Integer.MAX_VALUE;
        if (javacMessages != null) {
            for (String raw : javacMessages) {
                String m = raw == null ? "" : raw.trim();
                String p;
                int rank;
                Matcher x;
                if (m.startsWith("unclosed string literal") || m.startsWith("unclosed character literal")) {
                    p = "Unclosed quote in this step";
                    rank = 0;
                } else if (m.startsWith("cannot find symbol")) {
                    x = SYMBOL.matcher(m);
                    p = x.find() ? "Unknown name '" + x.group(1) + "' (not a defined variable, function or class)"
                            : "Unknown name in this step (not a defined variable, function or class)";
                    rank = 1;
                } else if ((x = TYPES.matcher(m)).find()) {
                    p = "Type mismatch: " + simple(x.group(1)) + " cannot be used as " + simple(x.group(2));
                    rank = 1;
                } else if ((x = DEFINED.matcher(m)).find()) {
                    p = "'" + x.group(1) + "' is already defined";
                    rank = 1;
                } else if ((x = UNREPORTED.matcher(m)).find()) {
                    p = "The code in this step can throw " + simple(x.group(1)) + "; catch it";
                    rank = 1;
                } else if (m.contains("might not have been initialized")) {
                    p = "A variable is used before it is given a value";
                    rank = 1;
                } else if (m.startsWith("unreachable statement")) {
                    p = "This step can never run (a step before it always exits)";
                    rank = 1;
                } else if (m.contains("expected") || m.startsWith("illegal start") || m.startsWith("not a statement")
                        || m.startsWith("illegal character") || m.contains("reached end of file")) {
                    p = "Syntax error in this step: check its quotes, brackets and operators";
                    rank = 2;
                } else {
                    p = "This step does not compile";
                    rank = 3;
                }
                if (rank < bestRank) {
                    best = p;
                    bestRank = rank;
                }
            }
        }
        return best == null ? "This step does not compile" : best;
    }
}
