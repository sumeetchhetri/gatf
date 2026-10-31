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

import com.gatf.selenium.CommandKeyword.Match;

/**
 * Δ221: one row of Command.ACTIONS, the element-verb sub-dispatch (type/click/select/hover/actions/…) that
 * Command.handleActions runs, both for a statement line and for the action after a `?? locator` wait. Like
 * {@link CommandKeyword}, a row is a literal (with its {@link Match}) or a test, plus a parse factory: a static method on
 * the command's class. The factory also gets the element the verb acts on when a wait statement already found it
 * ({@code fcmd}, null for a statement line). handleActions tries the rows in order and the first match wins, exactly as
 * the else-if chain it replaces did.
 *
 * tools/gen-commands/gen_commands.py reads the literal rows ({@code act(...)}) from Command.java's source, so a literal
 * row must stay on the form {@code act(MATCH, "literal", Class::factory)}. Rows built with {@link #actWhen} are
 * invisible to it; their keywords are listed by hand in the generator (REGEX_KEYWORDS).
 */
final class ActionKeyword {

    /** An element verb's parse factory. {@code fcmd} is the element a wait statement already found, or null. */
    @FunctionalInterface
    interface Factory {
        Command parse(String cmd, FindCommand fcmd, Object[] cmdDetails, CommandState state);
    }

    final Match match;
    final String literal;
    /** For {@link Match#TEST} rows: the test, given the line and its lower-cased form. */
    final BiPredicate<String, String> test;
    final Factory factory;

    private ActionKeyword(Match match, String literal, BiPredicate<String, String> test, Factory factory) {
        this.match = match;
        this.literal = literal;
        this.test = test;
        this.factory = factory;
    }

    /** A literal row. */
    static ActionKeyword act(Match match, String literal, Factory factory) {
        if (match == Match.TEST || literal == null || factory == null) throw new IllegalArgumentException("literal row: " + literal);
        return new ActionKeyword(match, literal, null, factory);
    }

    /** A row with its own test, given the line and its lower-cased form. */
    static ActionKeyword actWhen(BiPredicate<String, String> test, Factory factory) {
        if (test == null || factory == null) throw new IllegalArgumentException("test row");
        return new ActionKeyword(Match.TEST, null, test, factory);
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
    static ActionKeyword find(List<ActionKeyword> rows, String cmd) {
        String lc = cmd.toLowerCase();
        for (ActionKeyword k : rows) {
            if (k.matches(cmd, lc)) return k;
        }
        return null;
    }

    @Override
    public String toString() {
        return match == Match.TEST ? "actWhen(...)" : match + " \"" + literal + "\"";
    }
}
