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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ189: the parts of a Postman test script GATF can express, translated line by line: status-code assertions,
 * value assertions on the JSON body (GATF expected nodes) and variables captured from the body, a header or a cookie
 * (GATF workflow variables). Every other non-trivial line is returned as untranslated, with its index in the script,
 * so the importer can report it. Pure: no JavaScript is run.
 */
final class PostmanScripts {

    private PostmanScripts() {}

    static final class Out {
        int status;
        final List<String> nodes = new ArrayList<String>();
        final Map<String, String> captures = new LinkedHashMap<String, String>();
        /** {index in the script's lines, the line, why} */
        final List<String[]> untranslated = new ArrayList<String[]>();
    }

    private static final Pattern[] STATUS = {
        Pattern.compile("pm\\.response\\.to\\.have\\.status\\(\\s*(\\d{3})\\s*\\)"),
        Pattern.compile("pm\\.response\\.to\\.be\\.(ok)\\b"),
        Pattern.compile("pm\\.expect\\(\\s*pm\\.response\\.(?:code|status)\\s*\\)\\.to\\.(?:be\\.)?(?:eql|equal|equals|eq)\\(\\s*(\\d{3})\\s*\\)"),
        Pattern.compile("responseCode\\.code\\s*===?\\s*(\\d{3})"),
    };
    private static final Pattern ALIAS = Pattern.compile(
            "(?:var|let|const)\\s+([A-Za-z_$][\\w$]*)\\s*=\\s*(?:JSON\\.parse\\(\\s*responseBody\\s*\\)|pm\\.response\\.json\\(\\s*\\))\\s*;?");
    private static final String EXPR = "([A-Za-z_$][\\w$]*(?:\\(\\s*\\))?(?:\\.[A-Za-z_$][\\w$]*(?:\\(\\s*\\))?|\\[\\s*(?:\\d+|\"[^\"]*\"|'[^']*')\\s*\\])*)";
    private static final Pattern EXPECT = Pattern.compile("^pm\\.expect\\(\\s*" + EXPR + "\\s*\\)\\.to((?:\\.(?:not|be|have|deep|that|is|and))*)"
            + "\\.(eql|equal|equals|eq|include|includes|contain|contains|match|exist|undefined|null|ok)\\b\\s*(?:\\((.*)\\))?\\s*;?\\s*(?:\\}\\s*\\)\\s*;?)?$");
    private static final Pattern SET = Pattern.compile("^(?:pm\\.(?:environment|collectionVariables|globals|variables)\\.set|postman\\.set(?:Environment|Global)Variable)"
            + "\\(\\s*([\"'])([^\"']+)\\1\\s*,\\s*(.+?)\\s*\\)\\s*;?$");
    private static final Pattern HEADER = Pattern.compile("^(?:pm\\.response\\.headers\\.get|postman\\.getResponseHeader)\\(\\s*([\"'])([^\"']+)\\1\\s*\\)$");
    private static final Pattern COOKIE = Pattern.compile("^(?:pm\\.cookies\\.get|postman\\.getResponseCookie)\\(\\s*([\"'])([^\"']+)\\1\\s*\\)(?:\\.value)?$");
    private static final Pattern JSON_BODY = Pattern.compile("^pm\\.response\\.to\\.have\\.jsonBody\\(\\s*([\"'])([^\"']+)\\1\\s*\\)\\s*;?$");
    private static final Pattern NUM = Pattern.compile("^-?\\d+(\\.\\d+)?$");
    private static final Pattern REGEX = Pattern.compile("^/(.+)/([a-z]*)$");

    /** Translates a test script ({@code listen: test}). */
    static Out tests(String src) {
        Out o = new Out();
        Set<String> aliases = new HashSet<String>();
        String[] lines = src.split("\\r?\\n", -1);
        for (int i = 0; i < lines.length; i++) {
            String l = lines[i].trim();
            if (l.isEmpty() || l.startsWith("//")) continue;
            Matcher a = ALIAS.matcher(l);
            if (a.matches()) { aliases.add(a.group(1)); continue; }
            if (l.matches("(?s)^(if|else|for|while|switch)\\b.*") || l.contains("? ") || l.contains("setNextRequest")) {
                // Δ189 (verifier): a status code inside a condition is not an assertion
                o.untranslated.add(new String[] { String.valueOf(i), l, "conditional script logic is not translated" });
                continue;
            }
            int found = 0;
            for (Pattern p : STATUS) {
                Matcher m = p.matcher(l);
                if (m.find()) found = "ok".equals(m.group(1)) ? 200 : Integer.parseInt(m.group(1));
            }
            if (found > 0) { o.status = found; continue; }
            if (isScaffolding(l)) continue;
            String why = line(l, aliases, o);
            if (why != null) o.untranslated.add(new String[] { String.valueOf(i), l, why });
        }
        return o;
    }

    /** One assertion or capture line; returns null when translated, else the reason it is not. */
    private static String line(String l, Set<String> aliases, Out o) {
        Matcher jb = JSON_BODY.matcher(l);
        if (jb.matches()) { o.nodes.add(jb.group(2)); return null; }
        Matcher s = SET.matcher(l);
        if (s.matches()) {
            String name = ImportSecrets.varName(s.group(2)), v = s.group(3);
            Matcher h = HEADER.matcher(v), c = COOKIE.matcher(v);
            if (h.matches()) { o.captures.put(name, "#responseHeader[" + h.group(2) + "]"); return null; }
            if (c.matches()) { o.captures.put(name, "#responseCookie[" + c.group(2) + "]"); return null; }
            String path = path(v, aliases);
            if (path == null) return "the value is not a response body field, header or cookie — set the variable with a GATF workflow variable by hand";
            o.captures.put(name, path);
            return null;
        }
        Matcher e = EXPECT.matcher(l);
        if (!e.matches()) return "only status codes, body field values and variable captures are translated";
        String path = path(e.group(1), aliases);
        if (path == null) return "the asserted value is not a field of the JSON response body";
        boolean not = e.group(2) != null && e.group(2).contains(".not");
        String verb = e.group(3), arg = e.group(4) == null ? null : e.group(4).trim();
        switch (verb) {
            case "exist": case "ok":
                if (not) return "a negated existence check has no GATF equivalent";
                o.nodes.add(path);
                return null;
            case "undefined": case "null":
                if (!not) return "'is undefined/null' has no GATF equivalent";
                o.nodes.add(path);
                return null;
            case "match": {
                Matcher r = arg == null ? null : REGEX.matcher(arg);
                if (r == null || !r.matches() || not) return "only a positive /regex/ literal is translated";
                String re = r.group(1);
                if (r.group(2).replace("i", "").length() > 0) return "regex flags other than i are not translated";
                String java = (r.group(2).contains("i") ? "(?i)" : "") + (re.startsWith("^") ? "" : "(?s).*") + "(?:" + re + ")" + (re.endsWith("$") ? "" : ".*");
                return node(o, path, "regex", java);
            }
            default: {
                String v = literal(arg);
                if (v == null) return "the expected value is not a plain string, number or boolean";
                boolean contains = verb.startsWith("include") || verb.startsWith("contain");
                if (contains && not) return "'not include' has no GATF equivalent";
                return node(o, path, contains ? "contains" : not ? "!=" : "==", v);
            }
        }
    }

    private static String node(Out o, String path, String op, String value) {
        if (value.indexOf(',') >= 0 || path.indexOf(',') >= 0) return "GATF expected nodes are comma separated — a value with ',' cannot be expressed";
        o.nodes.add(path + "," + op + "," + value);
        return null;
    }

    /** A JS string, number or boolean literal → its text; null for anything else. */
    static String literal(String a) {
        if (a == null || a.isEmpty()) return null;
        char q = a.charAt(0);
        if ((q == '"' || q == '\'') && a.length() >= 2 && a.charAt(a.length() - 1) == q) {
            // Δ189 (verifier): a scanner, not a regex (a long literal overflowed the regex stack)
            StringBuilder b = new StringBuilder();
            for (int i = 1; i < a.length() - 1; i++) {
                char c = a.charAt(i);
                if (c == '\\' && i + 1 < a.length() - 1) { b.append(a.charAt(++i)); continue; }
                if (c == q) return null;
                b.append(c);
            }
            return b.toString();
        }
        if (NUM.matcher(a).matches() || a.equals("true") || a.equals("false")) return a;
        return null;
    }

    /** {@code jsonData.a.b[0]["c"]} or {@code pm.response.json().a} → JsonPath {@code a.b[0].c}; null if not a body field. */
    static String path(String expr, Set<String> aliases) {
        String e = expr.trim();
        String rest;
        if (e.startsWith("pm.response.json()")) rest = e.substring("pm.response.json()".length());
        else if (e.startsWith("JSON.parse(responseBody)")) rest = e.substring("JSON.parse(responseBody)".length());
        else {
            int cut = 0;
            while (cut < e.length() && (Character.isLetterOrDigit(e.charAt(cut)) || e.charAt(cut) == '_' || e.charAt(cut) == '$')) cut++;
            if (cut == 0 || !aliases.contains(e.substring(0, cut))) return null;
            rest = e.substring(cut);
        }
        if (rest.isEmpty()) return null;                      // the whole body
        StringBuilder p = new StringBuilder("$");
        Matcher m = Pattern.compile("\\.([A-Za-z_$][\\w$]*)|\\[\\s*(\\d+)\\s*\\]|\\[\\s*([\"'])([^\"']*)\\3\\s*\\]").matcher(rest);
        int at = 0;
        while (at < rest.length()) {
            if (!m.find(at) || m.start() != at) return null;
            if (m.group(1) != null) {
                if (m.group(1).equals("length")) return null;  // a JS property, not a field
                p.append('.').append(m.group(1));
            } else if (m.group(2) != null) p.append('[').append(m.group(2)).append(']');
            else p.append("['").append(m.group(4)).append("']");
            at = m.end();
        }
        return p.toString();
    }

    /** pm.test("…", function () { … }); wrappers and JSON.parse lines carry no assertion of their own. */
    static boolean isScaffolding(String l) {
        return l.matches("pm\\.test\\(.*(function\\s*\\(\\s*\\)|=>)\\s*\\{\\s*") || l.matches("\\}\\s*\\)\\s*;?")
                || l.matches("tests\\[.*\\]\\s*=\\s*responseCode\\.code\\s*===?\\s*\\d{3}\\s*;?")
                || l.equals("{") || l.equals("}") || l.equals("});");
    }
}
