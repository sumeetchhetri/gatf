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

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ163p (bug 6): parse-time lexical check of one seleasy line, so a broken quote is one seleasy error with a line and a
 * column instead of several javac errors on the generated Java ("unclosed string literal (generated line 133)").
 * <p>
 * It reads the line exactly as {@code Command.CommandState.sanitize} does: the same double-quote pattern masks every
 * {@code "…"} value, a trailing {@code // comment} is ignored (as {@code Command.stripTrailingLineComment} drops it),
 * and whatever {@code "} is left over is the error. Only double quotes are checked: a stray single quote
 * ({@code type O'Brien}, {@code type 'abc}) is emitted as plain text and compiles today, so flagging it would reject
 * working scripts. Pure: no Selenium or compiler types.
 */
public final class SelLexer {

    private SelLexer() {
    }

    /** The same double-quoted-value pattern as {@code CommandState.sanitize}. */
    static final Pattern DQ = Pattern.compile("\"(?:\\\\\\\"|[^\\\"])*\"");
    /** The same single-quoted-value pattern as {@code CommandState.sanitize} (its second pass). */
    static final Pattern SQ = Pattern.compile("'(?:\\\\'|[^'])*'");

    /** A lexical error: 1-based column in the raw line, and the seleasy message. */
    public static final class LexError {
        public final int column;
        public final String message;

        LexError(int column, String message) {
            this.column = column;
            this.message = message;
        }

        @Override
        public String toString() {
            return message;
        }
    }

    /**
     * The first lexical error in {@code raw} (a whole .sel line, leading whitespace included), or null. Callers skip
     * lines that are not seleasy statements (block comments, code blocks, value lists, {@code exec} Java).
     * <p>
     * Exactly what {@code sanitize} leaves unbalanced: every {@code "…"} value is masked, then every {@code '…'} value
     * (so a {@code "} inside {@code 'weird id"]'} is part of a value, as the runtime reads it), then a trailing comment
     * is dropped; a {@code "} still left is the error. Whether a well-formed value then compiles is javac's question
     * (reported per line in seleasy terms by {@link SelCompileErrors#plain}).
     */
    public static LexError check(String raw) {
        if (raw == null || raw.indexOf('"') < 0) return null;
        String rest = mask(mask(raw, DQ), SQ);
        // a full-line comment never reaches here (callers skip it); a trailing one is dropped as Command does
        String code = Command.stripTrailingLineComment(rest);
        int at = code.indexOf('"');
        if (at < 0) return null;
        int col = at + 1;
        // an odd quote after a closed value ("ab"c") or after plain text (abc") is a stray quote, not a start
        boolean opens = at == 0 || isOpener(raw.charAt(at - 1));
        if (opens) return new LexError(col, "Unclosed quote; started at column " + col);
        return new LexError(col, "Stray quote at column " + col + "; close the value or escape the quote as \\\"");
    }

    /** Same-length mask of every match (quote-free filler), so columns stay those of the raw line. */
    private static String mask(String s, Pattern p) {
        char[] c = s.toCharArray();
        Matcher m = p.matcher(s);
        while (m.find()) for (int i = m.start(); i < m.end(); i++) c[i] = '_';
        return new String(c);
    }

    private static boolean isOpener(char prev) {
        return Character.isWhitespace(prev) || prev == '@' || prev == '=' || prev == '(' || prev == '[' || prev == ',';
    }
}
