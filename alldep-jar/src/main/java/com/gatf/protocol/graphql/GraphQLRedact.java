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

import java.util.List;

import com.gatf.executor.report.TestCaseReport;

/**
 * Δ164: masks the values of credential-like GraphQL variables ({@code password}, {@code token}, {@code apiKey}, …) in
 * what a report keeps: request body, cURL line, error texts and the response (servers echo input in errors).
 * Δ174b: resolved {@code ${secret:…}} values are masked first by the global {@link com.gatf.secret.Redactor}; the
 * credential-named variable values stay local (registering them globally would mask them JVM-wide).
 */
public final class GraphQLRedact {

    public static final String MASK = "[redacted]";

    private GraphQLRedact() {
    }

    public static String mask(String text, List<String> secrets) {
        if (text == null) return text;
        String out = com.gatf.secret.Redactor.mask(text);   // Δ174b
        if (secrets == null || secrets.isEmpty()) return out;
        for (String s : secrets) {
            if (s == null || s.length() < 4) continue;
            out = out.replace(s, MASK);
            String json = GraphQLVariables.OM.getNodeFactory().textNode(s).toString();   // as it appears JSON-escaped
            String inner = json.substring(1, json.length() - 1);
            if (!inner.equals(s)) out = out.replace(inner, MASK);
        }
        return out;
    }

    static void report(TestCaseReport rep, List<String> secrets) {
        if ((secrets == null || secrets.isEmpty()) && !com.gatf.secret.Redactor.active()) return;   // Δ174b: resolved ${secret:…} values too
        rep.setRequestContent(mask(rep.getRequestContent(), secrets));
        rep.setCurlCmd(mask(rep.getCurlCmd(), secrets));
        rep.setError(mask(rep.getError(), secrets));
        rep.setErrorText(mask(rep.getErrorText(), secrets));
        rep.setResponseContent(mask(rep.getResponseContent(), secrets));
    }
}
