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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.Collections;

import com.gatf.executor.report.TestCaseReport;

/** Δ174b leak test, GraphQL seam: a resolved {@code ${secret:…}} value never reaches the report's body, curl line, errors or response. */
class GraphQLSecretLeakTest {

    static final String V = "lk174b-graphql-Fp7Tx3Hs1Qd6";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInGraphQLReport() {
        String v = SecretFixture.resolve("LK174B_GQL", V);
        TestCaseReport rep = new TestCaseReport();
        rep.setRequestContent("{\"query\":\"{ t }\",\"variables\":{\"tenant\":\"" + v + "\"}}");
        rep.setCurlCmd("curl -d '" + v + "'");
        rep.setError("bad tenant " + v);
        rep.setErrorText("trace " + v);
        rep.setResponseContent("{\"errors\":[{\"message\":\"unknown " + v + "\"}]}");
        GraphQLRedact.report(rep, Collections.<String>emptyList());
        for (String o : new String[] { rep.getRequestContent(), rep.getCurlCmd(), rep.getError(), rep.getErrorText(), rep.getResponseContent() }) {
            assertFalse(SecretFixture.leaks(o, V), o);
        }
        String plain = GraphQLRedact.mask("tenant " + v, null);
        assertFalse(SecretFixture.leaks(plain, V), plain);
    }
}
