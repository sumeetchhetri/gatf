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
package com.gatf.db;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Iterator;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Δ200: named binds in a JSON request body (the Mongo rule from Δ184, for the REST stores). A string value that is
 * exactly {@code ":name"} is replaced by the bound value <b>after</b> the JSON is parsed, so a bound value can never
 * add a key, an operator or a clause. Keys and longer strings are never touched.
 */
public final class JsonBinds {

    private static final Pattern BIND = Pattern.compile(":([A-Za-z_][A-Za-z0-9_]*)");
    private static final JsonNodeFactory F = JsonNodeFactory.instance;

    private JsonBinds() {
    }

    /** The JSON stores take named binds only; positional values have nowhere safe to go. */
    public static void refusePositional(DbQuery q, String store) {
        if (q.positional() != null && !q.positional().isEmpty()) {
            throw new DbException(store + " JSON queries take named binds (\":name\" values), not positional ones");
        }
    }

    /**
     * A copy of {@code node} with every {@code ":name"} string value bound.
     *
     * @param asText bind every value as a JSON string (DynamoDB attribute values: {@code {"N": ":qty"}}), except
     *               under a {@code BOOL} or {@code NULL} key, which takes a JSON boolean
     */
    public static JsonNode bind(JsonNode node, DbQuery q, boolean asText) {
        if (node == null) return null;
        if (node.isObject()) {
            ObjectNode out = F.objectNode();
            Iterator<Map.Entry<String, JsonNode>> it = node.fields();
            while (it.hasNext()) {
                Map.Entry<String, JsonNode> e = it.next();
                JsonNode v = bind(e.getValue(), q, asText);
                if (asText && (e.getKey().equals("BOOL") || e.getKey().equals("NULL")) && v.isTextual()) {
                    // DynamoDB {"BOOL": ":flag"} / {"NULL": ":x"} take a JSON boolean, not text
                    v = F.booleanNode(Boolean.parseBoolean(v.asText().trim()));
                }
                out.set(e.getKey(), v);
            }
            return out;
        }
        if (node.isArray()) {
            ArrayNode out = F.arrayNode();
            for (JsonNode x : node) out.add(bind(x, q, asText));
            return out;
        }
        if (node.isTextual()) {
            Matcher m = BIND.matcher(node.asText());
            if (m.matches()) {
                Optional<Object> v = q.named().apply(m.group(1));
                if (v != null && v.isPresent()) {
                    Object o = v.get() == DbValues.NULL ? null : v.get();
                    if (asText) return o == null ? F.nullNode() : F.textNode(DbValues.asString(o));
                    return value(o);
                }
                if (q.strict()) throw new DbException("No value bound for :" + m.group(1));
            }
        }
        return node;
    }

    /** A Java value as a JSON node (numbers stay numbers, maps and lists become objects and arrays). */
    public static JsonNode value(Object o) {
        if (o == null) return F.nullNode();
        if (o instanceof JsonNode) return (JsonNode) o;
        if (o instanceof String) return F.textNode((String) o);
        if (o instanceof Boolean) return F.booleanNode((Boolean) o);
        if (o instanceof Integer || o instanceof Short || o instanceof Byte) return F.numberNode(((Number) o).intValue());
        if (o instanceof Long) return F.numberNode((Long) o);
        if (o instanceof BigInteger) return F.numberNode((BigInteger) o);
        if (o instanceof BigDecimal) return F.numberNode((BigDecimal) o);
        if (o instanceof Double || o instanceof Float) return F.numberNode(((Number) o).doubleValue());
        try {
            return HttpDbProvider.JSON.valueToTree(o);
        } catch (IllegalArgumentException e) {
            return F.textNode(DbValues.asString(o));
        }
    }
}
