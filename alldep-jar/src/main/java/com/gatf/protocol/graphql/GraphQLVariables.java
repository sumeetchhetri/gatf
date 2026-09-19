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
package com.gatf.protocol.graphql;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ164: GraphQL variables, templated per value. The variables are parsed as JSON first; then each string leaf
 * (never a key, never the query) goes through the templater on its own, so a resolved value can never change the
 * structure of the request. A leaf ending in {@code ::int}, {@code ::float}, {@code ::bool} or {@code ::json} is sent
 * as that JSON type after resolution. Pure: no executor types.
 */
public final class GraphQLVariables {

    static final ObjectMapper OM = new ObjectMapper();
    private static final JsonNodeFactory NF = JsonNodeFactory.instance;
    private static final Pattern SENSITIVE = Pattern.compile("(?i).*(pass(word|wd)?|secret|token|api[-_]?key|auth(orization)?|credential|private[-_]?key|session).*");

    private GraphQLVariables() {
    }

    /**
     * @param json      the variables JSON object as written in the case (null/blank = no variables)
     * @param templater resolves `${var}` in one string value
     * @return the resolved variables object, or null when none were given
     * @throws IllegalArgumentException when the JSON is not an object or a cast does not apply
     */
    public static ObjectNode render(String json, UnaryOperator<String> templater) {
        if (json == null || json.trim().isEmpty()) return null;
        JsonNode n;
        try {
            n = OM.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("graphql variables are not valid JSON: " + firstLine(e.getMessage()));
        }
        if (n == null || n.isNull() || n.isMissingNode()) return null;
        if (!n.isObject()) throw new IllegalArgumentException("graphql variables must be a JSON object, got " + n.getNodeType());
        return (ObjectNode) resolve(n, templater == null ? UnaryOperator.identity() : templater, "$");
    }

    private static JsonNode resolve(JsonNode n, UnaryOperator<String> t, String path) {
        if (n.isObject()) {
            ObjectNode o = NF.objectNode();
            Iterator<Map.Entry<String, JsonNode>> it = n.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                o.set(e.getKey(), resolve(e.getValue(), t, path + "." + e.getKey()));
            }
            return o;
        }
        if (n.isArray()) {
            ArrayNode a = NF.arrayNode();
            int i = 0;
            for (JsonNode c : n) a.add(resolve(c, t, path + "[" + (i++) + "]"));
            return a;
        }
        if (n.isTextual()) return leaf(n.asText(), t, path);
        return n;
    }

    /** One string value: resolved, then cast when it ends with {@code ::type}. */
    static JsonNode leaf(String raw, UnaryOperator<String> t, String path) {
        String cast = null;
        String body = raw;
        int i = raw.lastIndexOf("::");
        if (i >= 0) {
            String c = raw.substring(i + 2).toLowerCase(Locale.ROOT);
            if (c.equals("int") || c.equals("float") || c.equals("bool") || c.equals("json") || c.equals("string")) {
                cast = c;
                body = raw.substring(0, i);
            }
        }
        String v = t.apply(body);
        if (v == null) v = "";
        if (cast == null || cast.equals("string")) return NF.textNode(v);
        String s = v.trim();
        try {
            switch (cast) {
                case "int":
                    return NF.numberNode(new BigInteger(s));
                case "float":
                    return NF.numberNode(new BigDecimal(s));
                case "bool":
                    if (s.equalsIgnoreCase("true")) return NF.booleanNode(true);
                    if (s.equalsIgnoreCase("false")) return NF.booleanNode(false);
                    throw new IllegalArgumentException();
                default:
                    return OM.readTree(s);
            }
        } catch (Exception e) {
            // the resolved value may be a secret: name the variable and the type, never the value
            throw new IllegalArgumentException("graphql variable " + path + ": the resolved value is not a valid " + cast);
        }
    }

    /** Values of variables whose names look like credentials (masked in reports until Δ174's redactor). */
    public static List<String> sensitiveValues(JsonNode vars) {
        List<String> out = new ArrayList<String>();
        collect(vars, null, out);
        return out;
    }

    private static void collect(JsonNode n, String key, List<String> out) {
        if (n == null) return;
        if (n.isObject()) {
            Iterator<Map.Entry<String, JsonNode>> it = n.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                collect(e.getValue(), e.getKey(), out);
            }
        } else if (n.isArray()) {
            for (JsonNode c : n) collect(c, key, out);
        } else if (key != null && SENSITIVE.matcher(key).matches() && !n.isNull()) {
            String v = n.asText();
            if (v.length() >= 4) out.add(v);
        }
    }

    static String firstLine(String s) {
        if (s == null) return "";
        int i = s.indexOf('\n');
        return i < 0 ? s : s.substring(0, i);
    }
}
