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

/**
 * Δ163p: the "<file>:<line>" that the generated code passes to {@code __set__cln__} before every step. The line is after
 * the LAST colon: a Windows path has a drive colon ({@code D:\proj\tests\Ip_clinical.sel:42}), and splitting at the
 * first one made the file "D" and the line 0 on every Windows run (the runner showed "L0 D: Fail:…"). Pure.
 */
public final class SelFileLine {

    private SelFileLine() {
    }

    /** {file, line} or null when {@code s} has no ":<digits>" suffix. */
    public static Object[] parse(String s) {
        if (s == null) return null;
        int c = s.lastIndexOf(':');
        if (c <= 0 || c == s.length() - 1) return null;
        String n = s.substring(c + 1);
        for (int i = 0; i < n.length(); i++) if (!Character.isDigit(n.charAt(i))) return null;
        if (n.length() > 9) return null;
        return new Object[] { s.substring(0, c), Integer.valueOf(n) };
    }

    /**
     * {@code file} relative to {@code base} for messages, with '/' separators. Windows paths compare with either separator
     * and the drive letter in any case ({@code d:\proj} vs {@code D:/proj}); a file outside {@code base} keeps its full path.
     */
    public static String relative(String file, String base) {
        if (file == null) return null;
        String f = file.replace('\\', '/');
        if (base == null || base.isEmpty()) return f;
        String b = base.replace('\\', '/');
        while (b.endsWith("/") && b.length() > 1) b = b.substring(0, b.length() - 1);
        boolean drive = (b.length() >= 2 && b.charAt(1) == ':') || b.startsWith("//");   // drive or UNC: Windows, any case
        boolean under = drive ? f.regionMatches(true, 0, b, 0, b.length()) : f.startsWith(b);
        if (!under || (f.length() > b.length() && f.charAt(b.length()) != '/')) return f;
        String r = f.substring(b.length());
        return r.startsWith("/") ? r.substring(1) : r;
    }
}
