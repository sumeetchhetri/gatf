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

import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Δ221: "did you mean" for an unknown statement word. The candidates are the word keywords of the jar's
 * {@code /seleasy/commands.json}: words of letters, digits and '-' ({@code click}, {@code ele-screenshot},
 * {@code wait for}); the symbol keywords ({@code ??}, {@code #p}) are left out. The word is compared with a keyword's
 * first word, so {@code wait} suggests {@code wait for} and {@code wait till visible}. A keyword is suggested when that
 * edit distance (insert, delete, substitute, or swap two neighbouring letters) is at most 2, and at most a third of the
 * word's length (at least 1), so a short word is never "corrected" into an unrelated keyword ({@code clik}: 1 edit,
 * {@code ele-screnshot}: up to 2). A word that does not start with a letter ({@code #sql}) or names a built-in plugin
 * ({@code api}) gets no suggestion. Every keyword at the smallest distance is named, up to three, in catalog order.
 * Pure: no Selenium types.
 */
final class KeywordSuggest {

    static final int MAX_DISTANCE = 2;
    private static final Pattern WORD = Pattern.compile("[a-z][a-z0-9-]*(?: [a-z][a-z0-9-]*)*");
    private static volatile List<String> catalog;

    private KeywordSuggest() {
    }

    /** The word keywords of the jar's commands.json, lower case, in catalog order (empty if it can't be read). */
    static List<String> catalogKeywords() {
        List<String> c = catalog;
        if (c == null) {
            List<String> out = new ArrayList<String>();
            try (InputStream in = KeywordSuggest.class.getResourceAsStream("/seleasy/commands.json")) {
                if (in != null) {
                    for (JsonNode k : new ObjectMapper().readTree(in).path("commands")) {
                        String kw = k.path("keyword").asText("").toLowerCase(Locale.ROOT);
                        if (WORD.matcher(kw).matches() && !out.contains(kw)) out.add(kw);
                    }
                }
            } catch (Exception e) {
                // no suggestion is better than a parse error about the catalog
            }
            catalog = c = Collections.unmodifiableList(out);
        }
        return c;
    }

    /**
     * The keywords nearest {@code word} (see the class comment), or an empty list: also when the word is itself a keyword
     * or one of {@code names} (a declared subtest / func: never "corrected").
     */
    static List<String> nearest(String word, Collection<String> keywords, Collection<String> names) {
        List<String> out = new ArrayList<String>();
        if (word == null) return out;
        String w = word.trim().toLowerCase(Locale.ROOT);
        if (w.length() < 3 || !Character.isLetter(w.charAt(0))) return out;   // `i`, `it`, `do`: too short to guess
        for (String b : PluginCatalog.BUILTIN) if (b.startsWith(w + "=")) return out;   // name=class@method
        if (names != null) {
            for (String n : names) {
                if (n == null) continue;
                String t = n.trim().toLowerCase(Locale.ROOT);
                int sp = t.indexOf(' ');
                if (t.equals(w) || (sp > 0 && t.substring(0, sp).equals(w))) return out;   // `clik twice` declared: `clik twise` is not a keyword typo
            }
        }
        int best = Integer.MAX_VALUE;
        for (String k : keywords) {
            if (k.equals(w)) return new ArrayList<String>();
        }
        for (String k : keywords) {
            int sp = k.indexOf(' ');
            int d = distance(w, sp < 0 ? k : k.substring(0, sp), MAX_DISTANCE);
            if (d > Math.min(MAX_DISTANCE, Math.max(1, w.length() / 3))) continue;
            if (d < best) {
                best = d;
                out.clear();
            }
            if (d == best && out.size() < 3) out.add(k);
        }
        return out;
    }

    /** "; did you mean `click`?" (or "`close` or `else`"), or "" when nothing is near. */
    static String didYouMean(String word, Collection<String> names) {
        List<String> n = nearest(word, catalogKeywords(), names);
        if (n.isEmpty()) return "";
        StringBuilder b = new StringBuilder("; did you mean ");
        for (int i = 0; i < n.size(); i++) {
            if (i > 0) b.append(i == n.size() - 1 ? " or " : ", ");
            b.append('`').append(n.get(i)).append('`');
        }
        return b.append('?').toString();
    }

    /**
     * Optimal-string-alignment distance (Levenshtein plus swapping two neighbouring characters), or {@code max + 1} as
     * soon as it must exceed {@code max}.
     */
    static int distance(String a, String b, int max) {
        if (Math.abs(a.length() - b.length()) > max) return max + 1;
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) d[i][0] = i;
        for (int j = 0; j <= b.length(); j++) d[0][j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int rowMin = Integer.MAX_VALUE;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int v = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    v = Math.min(v, d[i - 2][j - 2] + 1);
                }
                d[i][j] = v;
                rowMin = Math.min(rowMin, v);
            }
            if (rowMin > max) return max + 1;
        }
        return d[a.length()][b.length()];
    }
}
