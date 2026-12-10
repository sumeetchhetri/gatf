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

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.UndeclaredThrowableException;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;

import com.gatf.selenium.SeleniumTest.FailureException;
import com.gatf.selenium.SeleniumTest.GatfRunTimeError;
import com.gatf.selenium.SeleniumTest.SubTestException;

/**
 * Δ244b (D2): a failure keeps its type. A script that failed in a {@code <<< >>>} Java block showed only
 * {@code empty String}: the message of a {@code NumberFormatException}, with its type dropped. For anything that is
 * not one of GATF's own failures, the simple class name goes first ({@code NumberFormatException: empty String}) on
 * the console, in the report and in the {@code playTest} error tuple, and {@link #of} is the tuple's {@code errorType}.
 * <p>
 * GATF's own failures keep their message unchanged and have no type: {@link GatfRunTimeError} (element not found,
 * {@code fail}, subtest pass/warn/fail, parse errors), any {@link AssertionError} (GATF assertions, soft failures),
 * anything in a {@code com.gatf} package, and a bare {@link RuntimeException} / {@link Exception}, whose type says
 * nothing that the message doesn't.
 */
public final class ErrorType {

    private ErrorType() {
    }

    /** The failure under GATF's wrappers ({@code FailureException}, a subtest's, reflection / future wrappers). */
    public static Throwable root(Throwable t) {
        Throwable c = t;
        for (int i = 0; c != null && i < 16; i++) {
            Throwable next = null;
            if (c instanceof FailureException) next = ((FailureException) c).err;
            else if (c instanceof SubTestException) next = ((GatfRunTimeError) c).err;
            else if (c instanceof InvocationTargetException || c instanceof UndeclaredThrowableException
                    || c instanceof ExecutionException || c instanceof CompletionException) next = c.getCause();
            else if (c.getClass() == RuntimeException.class && c.getCause() != null && c.getMessage() != null
                    && c.getMessage().equals(c.getCause().toString())) next = c.getCause();   // new RuntimeException(cause)
            if (next == null || next == c) return c;
            c = next;
        }
        return c;
    }

    /** The simple class name to show for {@code t}, or null for GATF's own failures (see the class comment). */
    public static String of(Throwable t) {
        Throwable r = root(t);
        if (r == null || r instanceof GatfRunTimeError || r instanceof AssertionError) return null;
        Class<?> k = r.getClass();
        if (k == RuntimeException.class || k == Exception.class) return null;
        if (k.getName().startsWith("com.gatf.")) return null;
        String n = k.getSimpleName();
        return n.isEmpty() ? k.getName() : n;
    }

    /** {@code t}'s message with its type first ({@code NumberFormatException: empty String}); GATF's own: unchanged. */
    public static String message(Throwable t) {
        if (t == null) return null;
        String type = of(t);
        String m = t.getMessage();
        if (type == null) return m;
        String rm = root(t).getMessage();
        if (m == null || m.equals(String.valueOf(root(t)))) m = rm;   // a wrapper whose message is the cause's toString()
        if (m == null || m.isEmpty()) return type;
        return m.startsWith(type + ":") || m.startsWith(root(t).getClass().getName() + ":") ? m : type + ": " + m;
    }

    /** The one console line: {@code NumberFormatException: empty String (line 1114 in tests/a.sel)}. */
    public static String line(Throwable t, int line, String file) {
        String m = message(t);
        String first = m == null ? "" : m.split("\r?\n", 2)[0].trim();
        if (line <= 0) return first;
        return first + " (line " + line + (file == null || file.isEmpty() ? "" : " in " + file) + ")";
    }

    /** The error tuple {@code [line text, line, file, message, errorType]}: the first four as before, then the type. */
    public static Object[] details(Object cmd, int line, String file, Throwable t) {
        return new Object[] {cmd, line, file, message(t), of(t)};
    }

    /** The {@code errorType} of an error tuple (its 5th element), or null. */
    public static String typeOf(Object[] details) {
        return details != null && details.length > 4 && details[4] instanceof String ? (String) details[4] : null;
    }
}
