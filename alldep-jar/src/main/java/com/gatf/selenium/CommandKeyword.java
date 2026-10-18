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
import java.util.function.BiPredicate;

/**
 * Δ207: one row of {@link Command#KEYWORDS}, the seleasy statement dispatch: how a line is matched, and the parse
 * factory (a static method on the command's class) that builds the command from it. Command.parse tries the rows in
 * order and the first match wins, exactly as the else-if chain it replaces did.
 *
 * tools/gen-commands/gen_commands.py reads the literal rows ({@code kw(...)}) from Command.java's source to build
 * docs/seleasy/commands.json, so a literal row must stay on the form {@code kw(MATCH, "literal", Class::factory)}.
 * Rows built with {@link #when} (regular expressions and other tests) are invisible to it; their keywords are listed
 * by hand in the generator.
 */
final class CommandKeyword {

    /** How a literal row matches the (sanitized) line: case-sensitive or on its lower-cased form, as a prefix or the whole line. */
    enum Match {
        /** {@code cmd.startsWith(literal)} */
        STARTS,
        /** {@code cmd.toLowerCase().startsWith(literal)} */
        STARTS_LC,
        /** {@code cmd.equals(literal)} */
        EQUALS,
        /** {@code cmd.toLowerCase().equals(literal)} */
        EQUALS_LC,
        /** {@code cmd.equalsIgnoreCase(literal)} */
        EQUALS_IC,
        /** a {@link #when} row: its own test */
        TEST
    }

    /** A keyword's parse factory: builds the statement's command from the line; it may also update the parser state. */
    @FunctionalInterface
    interface Factory {
        Command parse(String cmd, Object[] cmdDetails, CommandState state);
    }

    final Match match;
    final String literal;
    /** For {@link Match#TEST} rows: the test, given the line and its lower-cased form. */
    final BiPredicate<String, String> test;
    final Factory factory;

    private CommandKeyword(Match match, String literal, BiPredicate<String, String> test, Factory factory) {
        this.match = match;
        this.literal = literal;
        this.test = test;
        this.factory = factory;
    }

    /** A literal row. */
    static CommandKeyword kw(Match match, String literal, Factory factory) {
        if (match == Match.TEST || literal == null || factory == null) throw new IllegalArgumentException("literal row: " + literal);
        return new CommandKeyword(match, literal, null, factory);
    }

    /** A row with its own test, given the line and its lower-cased form. */
    static CommandKeyword when(BiPredicate<String, String> test, Factory factory) {
        if (test == null || factory == null) throw new IllegalArgumentException("test row");
        return new CommandKeyword(Match.TEST, null, test, factory);
    }

    boolean matches(String cmd, String lc) {
        switch (match) {
            case STARTS: return cmd.startsWith(literal);
            case STARTS_LC: return lc.startsWith(literal);
            case EQUALS: return cmd.equals(literal);
            case EQUALS_LC: return lc.equals(literal);
            case EQUALS_IC: return cmd.equalsIgnoreCase(literal);
            default: return test.test(cmd, lc);
        }
    }

    /** The first row that matches the line, or null. */
    static CommandKeyword find(List<CommandKeyword> rows, String cmd) {
        String lc = cmd.toLowerCase();
        for (CommandKeyword k : rows) {
            if (k.matches(cmd, lc)) return k;
        }
        return null;
    }

    @Override
    public String toString() {
        return match == Match.TEST ? "when(...)" : match + " \"" + literal + "\"";
    }
}
