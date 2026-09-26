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
package com.gatf.protocol.ws;

import java.math.BigDecimal;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectReader;

/**
 * Δ166: decides whether one WebSocket message or SSE event's data is the one a step expects.
 * <ul>
 * <li>{@code text}: the message contains the pattern (plain substring);</li>
 * <li>{@code regex}: the pattern is found in the message ({@link java.util.regex.Matcher#find()});</li>
 * <li>{@code json}: the message is JSON and the pattern is a subset of it: every field of an expected object is
 * present and matches, arrays match element by element with the same length, numbers compare by value.</li>
 * </ul>
 */
public final class MessageMatcher {

    public enum Mode {
        TEXT, REGEX, JSON;

        public static Mode of(String s) {
            if (s == null || s.trim().isEmpty()) return TEXT;
            try {
                return valueOf(s.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                throw new IllegalArgumentException("unknown match mode '" + s + "' (use json, regex or text)");
            }
        }
    }

    /** Strict: trailing text after the JSON value ({@code {"a":1} junk}) is not JSON. */
    private static final ObjectReader OM = new com.fasterxml.jackson.databind.ObjectMapper().reader().with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    /** Messages longer than this are not parsed as JSON (bounded work per message). */
    static final int MAX_JSON_CHARS = 1 << 20;

    private final Mode mode;
    private final String pattern;
    private final Pattern regex;
    private final JsonNode json;

    private MessageMatcher(Mode mode, String pattern) {
        this.mode = mode;
        this.pattern = pattern;
        if (pattern == null) throw new IllegalArgumentException("missing pattern");
        if (mode == Mode.REGEX) {
            try {
                regex = Pattern.compile(pattern, Pattern.DOTALL);
            } catch (PatternSyntaxException e) {
                throw new IllegalArgumentException("invalid regex: " + e.getDescription());
            }
            json = null;
        } else if (mode == Mode.JSON) {
            regex = null;
            try {
                json = OM.readTree(pattern);
            } catch (Exception e) {
                throw new IllegalArgumentException("invalid JSON pattern: " + firstLine(e.getMessage()));
            }
            if (json == null || json.isMissingNode()) throw new IllegalArgumentException("invalid JSON pattern: empty");
        } else {
            regex = null;
            json = null;
        }
    }

    public static MessageMatcher of(Mode mode, String pattern) {
        return new MessageMatcher(mode == null ? Mode.TEXT : mode, pattern);
    }

    public static MessageMatcher of(String mode, String pattern) {
        return of(Mode.of(mode), pattern);
    }

    public Mode mode() {
        return mode;
    }

    public String pattern() {
        return pattern;
    }

    public boolean matches(String message) {
        if (message == null) return false;
        switch (mode) {
        case REGEX:
            return regex.matcher(message).find();
        case JSON:
            if (message.length() > MAX_JSON_CHARS) return false;
            JsonNode actual;
            try {
                actual = OM.readTree(message);
            } catch (Exception e) {
                return false;
            }
            return actual != null && subset(json, actual);
        default:
            return message.contains(pattern);
        }
    }

    /** True when {@code expected} is contained in {@code actual} (see the class comment). */
    static boolean subset(JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            if (!actual.isObject()) return false;
            Iterator<Map.Entry<String, JsonNode>> it = expected.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> f = it.next();
                JsonNode a = actual.get(f.getKey());
                if (a == null || !subset(f.getValue(), a)) return false;
            }
            return true;
        }
        if (expected.isArray()) {
            if (!actual.isArray() || actual.size() != expected.size()) return false;
            for (int i = 0; i < expected.size(); i++) {
                if (!subset(expected.get(i), actual.get(i))) return false;
            }
            return true;
        }
        if (expected.isNumber()) {
            if (!actual.isNumber()) return false;
            BigDecimal e = expected.decimalValue(), a = actual.decimalValue();
            return e.compareTo(a) == 0;
        }
        return expected.equals(actual);
    }

    public String describe() {
        return mode.name().toLowerCase(Locale.ROOT) + " " + SecretMask.text(pattern);
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
