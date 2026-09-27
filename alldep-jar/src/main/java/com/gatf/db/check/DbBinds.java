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
package com.gatf.db.check;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.gatf.db.DbException;
import com.gatf.db.DbValues;
import com.jayway.jsonpath.DocumentContext;
import com.jayway.jsonpath.JsonPath;

/**
 * Δ185: where an assertion's {@code :name} binds get their values. Pure: the response body, the templater and the
 * fallback lookup are passed in.
 * <ul>
 * <li>{@code binds} entry whose source starts with {@code $.} or {@code $[}: a JSONPath into the response body (the
 * value keeps its JSON type: number, string, boolean; an object or array binds as JSON text);</li>
 * <li>any other source: templated ({@code ${orderId}}, a literal);</li>
 * <li>either may end in a type suffix, {@code ::int}, {@code ::long}, {@code ::decimal}, {@code ::double},
 * {@code ::bool} or {@code ::string}, for drivers that won't convert a string (Postgres: {@code id = :id} with a
 * text value fails);</li>
 * <li>a {@code :name} with no entry: the fallback (the case's workflow variables, or the script's variables).</li>
 * </ul>
 * The value is always bound through the provider ({@code PreparedStatement} / a BSON value), never spliced.
 */
public final class DbBinds {

    private static final Pattern TYPE = Pattern.compile("^(.*)::(int|long|decimal|double|bool|boolean|string)$", Pattern.DOTALL);

    private DbBinds() {
    }

    /**
     * @param sources  name → source, may be null
     * @param body     the response body for JSONPath sources, may be null
     * @param templater for non-JSONPath sources, may be null
     * @param fallback names without a source, may be null
     */
    public static Function<String, Optional<Object>> of(Map<String, String> sources, String body, UnaryOperator<String> templater,
            Function<String, Optional<Object>> fallback) {
        Map<String, String> src = sources == null ? new LinkedHashMap<>() : new LinkedHashMap<>(sources);
        Map<String, Object> cache = new LinkedHashMap<>();
        DocumentContext[] doc = new DocumentContext[1];
        return name -> {
            if (src.containsKey(name)) {
                synchronized (cache) {
                    if (!cache.containsKey(name)) cache.put(name, resolve(name, src.get(name), body, templater, doc));
                    return Optional.of(cache.get(name));
                }
            }
            return fallback == null ? Optional.empty() : fallback.apply(name);
        };
    }

    static Object resolve(String name, String source, String body, UnaryOperator<String> templater, DocumentContext[] doc) {
        String s = source == null ? "" : source.trim();
        String type = null;
        Matcher m = TYPE.matcher(s);
        if (m.matches()) {
            s = m.group(1).trim();
            type = m.group(2);
        }
        Object v;
        if (s.startsWith("$.") || s.startsWith("$[") || s.equals("$")) {
            if (body == null || body.trim().isEmpty()) {
                throw new DbException("bind :" + name + ": " + s + " needs a JSON response body, and the response has none");
            }
            try {
                if (doc[0] == null) doc[0] = JsonPath.parse(body);
                v = doc[0].read(s);
            } catch (RuntimeException e) {
                throw new DbException("bind :" + name + ": " + s + " not found in the response (" + e.getClass().getSimpleName() + ")");
            }
            if (v instanceof List && ((List<?>) v).size() == 1 && !s.equals("$") && isIndefinite(s)) {
                v = ((List<?>) v).get(0);   // a filter that matched one element binds that element
            }
            if (v instanceof Map || v instanceof List) v = DbValues.asString(v);
        } else {
            v = templater != null && s.indexOf('$') >= 0 ? templater.apply(s) : s;
        }
        if (v == null) return DbValues.NULL;
        return type == null ? v : coerce(name, v, type);
    }

    private static boolean isIndefinite(String path) {
        return path.contains("[?") || path.contains("..") || path.contains("[*]");
    }

    static Object coerce(String name, Object v, String type) {
        String t = String.valueOf(v).trim();
        try {
            switch (type) {
                case "int": return Integer.valueOf(new BigDecimal(t).intValueExact());
                case "long": return Long.valueOf(new BigDecimal(t).longValueExact());
                case "decimal": return new BigDecimal(t);
                case "double": return Double.valueOf(t);
                case "bool":
                case "boolean":
                    if (t.equalsIgnoreCase("true") || t.equals("1")) return Boolean.TRUE;
                    if (t.equalsIgnoreCase("false") || t.equals("0")) return Boolean.FALSE;
                    throw new NumberFormatException();
                default: return String.valueOf(v);
            }
        } catch (NumberFormatException | ArithmeticException e) {
            throw new DbException("bind :" + name + ": '" + DbCheckResult.cell(t) + "' is not a valid " + type);
        }
    }
}
