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

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Set;

/**
 * Δ243a: a browser closed by hand during a run (or one that died) reaches the runner as one of several WebDriver /
 * DevTools errors, each with a long stack and a page of capabilities. They all become one line,
 * {@code Browser was closed during the run (line N in <file>)}, in the console, the report and the playTest error;
 * the full stack goes to the debug log only. Pure: classes are matched by name, so no Selenium type is needed.
 */
public final class BrowserClosed {

    private BrowserClosed() {
    }

    /** Exception classes (simple names, any superclass) that mean the session is gone. */
    static final String[] CLASSES = { "NoSuchSessionException" };

    /** Message fragments (lower case) that mean the browser or its DevTools connection is gone. */
    static final String[] MARKERS = { "invalid session id", "chrome not reachable", "disconnected: not connected to devtools",
            "session id is null", "the cdp connection is closed", "the cdp connection closed" };

    /** Whether {@code t} or any cause of it says the browser was closed. */
    public static boolean isClosed(Throwable t) {
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        for (Throwable c = t; c != null && seen.add(c) && seen.size() <= 32; c = c.getCause()) {
            for (Class<?> k = c.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
                for (String n : CLASSES) if (n.equals(k.getSimpleName())) return true;
            }
            if (c instanceof com.gatf.selenium.cdp.CdpException && ((com.gatf.selenium.cdp.CdpException) c).closed()) return true;
            // only the driver's own errors, and only their first line: a page's text ("Invalid session id, please log
            // in again") in a JavaScript error or an assertion message is not a closed browser
            if (!webDriverError(c)) continue;
            String m = c.getMessage();
            if (m == null) continue;
            int nl = m.indexOf('\n');
            String l = (nl < 0 ? m : m.substring(0, nl)).toLowerCase(Locale.ROOT);
            if (l.startsWith("javascript error")) continue;
            for (String s : MARKERS) if (l.contains(s)) return true;
        }
        return false;
    }

    /** A WebDriverException (by name, any superclass) other than a JavaScriptException. */
    private static boolean webDriverError(Throwable c) {
        boolean wde = false;
        for (Class<?> k = c.getClass(); k != null && k != Object.class; k = k.getSuperclass()) {
            if ("JavascriptException".equals(k.getSimpleName())) return false;
            if ("WebDriverException".equals(k.getSimpleName())) wde = true;
        }
        return wde;
    }

    /** The one line: {@code Browser was closed during the run (line N in <file>)}; without a line, without the brackets' line. */
    public static String message(int line, String file) {
        String f = file == null || file.isEmpty() ? null : file.replace('\\', '/');
        if (line > 0 && f != null) return "Browser was closed during the run (line " + line + " in " + f + ")";
        if (f != null) return "Browser was closed during the run (in " + f + ")";
        if (line > 0) return "Browser was closed during the run (line " + line + ")";
        return "Browser was closed during the run";
    }
}
