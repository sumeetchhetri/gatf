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
package com.gatf.executor.validator;

import static org.assertj.core.api.Assertions.assertThat;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.validator.ResponseValidatorsTest.FakeResponse;
import java.util.ArrayList;
import java.util.Arrays;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Δ187b (F-1): a plain-path {@code expectedNodes} entry with an operator ({@code path,==,value}) must compare the
 * node's value, for every validator and every operator. On the base, {@code validate} only checked that the node
 * existed, so a wrong value passed; {@code gatf.assert.legacyExistsOnly} restores that behaviour.
 */
class ResponseValidatorCompareTest {

    static final String PROP = "gatf.assert.legacyExistsOnly";

    AcceptanceTestContext ctx;
    GatfExecutorConfig cfg;

    @BeforeEach
    void context() {
        System.clearProperty(PROP);
        cfg = new GatfExecutorConfig();
        ctx = new AcceptanceTestContext(cfg, getClass().getClassLoader());
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
    }

    @AfterEach
    void clear() {
        System.clearProperty(PROP);
    }

    private static TestCase tc(String... nodes) {
        TestCase t = new TestCase();
        t.setName("t");
        t.setUrl("/x");
        t.setSimulationNumber(0);
        t.setAexpectedNodes(new ArrayList<>(Arrays.asList(nodes)));
        return t;
    }

    private TestCaseReport run(ResponseValidator v, String body, FakeResponse r, String... nodes) {
        TestCaseReport rep = new TestCaseReport();
        rep.setResponseContent(body);
        rep.setResHeaders(r.headers);
        v.validate(r, tc(nodes), rep, ctx);
        return rep;
    }

    private TestCaseReport json(String... nodes) {
        return run(new JSONResponseValidator(), JSON, new FakeResponse(), nodes);
    }

    private static void passes(TestCaseReport rep) {
        assertThat(rep.getStatus()).as(String.valueOf(rep.getError())).isEqualTo("Success");
    }

    private static void fails(TestCaseReport rep, String... inError) {
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getFailureReason()).isEqualTo("NodeValidationFailed");
        for (String s : inError) assertThat(rep.getError()).contains(s);
    }

    static final String JSON = "{\"id\":7,\"n\":2,\"price\":1299.99,\"user\":{\"name\":\"ann\",\"email\":\"\",\"nick\":null},"
            + "\"tags\":[\"new\",\"sale\"],\"csv\":\"a,b,c\",\"ver\":\"v2.5\"}";

    // ---- the F-1 reproduction: failed on the base (a wrong value passed) -----------------------------------------

    @Test
    void aWrongJsonValueFails() {
        fails(json("user.name,==,bob"), "user.name", "bob", "ann");
        fails(json("$.id,==,8"), "$.id");
    }

    @Test
    void aWrongXmlValueFails() {
        String xml = "<root><count>2</count><item id=\"a1\"><name>x</name></item></root>";
        fails(run(new XMLResponseValidator(), xml, new FakeResponse(), "root.item.name,==,y"), "root.item.name");
        fails(run(new XMLResponseValidator(), xml, new FakeResponse(), "root.item.@id,==,a2"), "root.item.@id");
        passes(run(new XMLResponseValidator(), xml, new FakeResponse(), "root.item.name,==,x", "root.item.@id,==,a1",
                "root.count,>=,2"));
    }

    @Test
    void aWrongSoapValueFails() {
        String soap = "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body>"
                + "<GetUserResponse><GetUserResult><id>9</id></GetUserResult></GetUserResponse></soap:Body></soap:Envelope>";
        String path = "Envelope.Body.GetUserResponse.GetUserResult.id";
        fails(run(new SOAPResponseValidator(), soap, new FakeResponse(), path + ",==,10"), path);
        passes(run(new SOAPResponseValidator(), soap, new FakeResponse(), path + ",==,9"));
    }

    @Test
    void aWrongTextValueFails() {
        fails(run(new TextResponseValidator(), "a=1&b=two", new FakeResponse(), "b,==,three"), "b");
        passes(run(new TextResponseValidator(), "a=1&b=two", new FakeResponse(), "b,==,two", "a,!=,2"));
    }

    @Test
    void aWrongGrpcStyleJsonValueFailsToo() {
        // gRPC responses go through the JSON validator (GrpcCaseExecutor), so they get the same fix
        fails(json("$.tags[0],==,old"), "$.tags[0]");
    }

    // ---- every operator, pass and fail ------------------------------------------------------------------------------

    @Test
    void everyBinaryOperatorComparesThePlainPathValue() {
        passes(json("user.name,==,ann", "user.name,!=,bob", "ver,startswith,v2", "ver,endswith,.5",
                "ver,contains,2.", "ver,regex,v\\d\\.\\d", "$.tags,contains,sale", "id,<,8", "id,<=,7",
                "id,>,6", "id,>=,7", "price,==,1299.99"));
        fails(json("user.name,!=,ann"), "user.name");
        fails(json("ver,startswith,v3"), "ver");
        fails(json("ver,endswith,.6"), "ver");
        fails(json("ver,contains,9"), "ver");
        fails(json("ver,regex,v\\d"), "ver");
        fails(json("id,<,7"), "id");
        fails(json("id,<=,6"), "id");
        fails(json("id,>,7"), "id");
        fails(json("id,>=,8"), "id");
    }

    @Test
    void orderingIsNumericWhenBothSidesAreNumbers() {
        // 7 < 10 numerically, though "7" > "10" as strings
        passes(json("id,<,10", "n,<,10", "price,>,999.5"));
        fails(json("id,>,10"), "id");
        // otherwise lexical, and the sign of compareTo is used (the base required compareTo == -1 / +1 exactly)
        passes(json("user.name,<,b", "user.name,<,zz", "user.name,>,a"));
        fails(json("user.name,>,b"), "user.name");
    }

    @Test
    void unaryOperatorsReadTheNodeValue() {
        // on the base nodeVal was never read: isnull always passed, isnotnull and isblank always failed
        passes(json("user.name,isnotnull", "user.missing,isnull", "user.nick,isnull", "user.email,isblank",
                "user.name,isnotblank"));
        fails(json("user.name,isnull"), "user.name");
        fails(json("user.missing,isnotnull"), "user.missing");
        fails(json("user.name,isblank"), "user.name");
        fails(json("user.email,isnotblank"), "user.email");
        fails(json("user.missing,isnotblank"), "user.missing");
    }

    @Test
    void unaryOperatorsWorkOnHeadersAndCookiesToo() {
        FakeResponse r = new FakeResponse().header("X-Ver", "v2.5").header("Set-Cookie", "sid=abc");
        passes(run(new JSONResponseValidator(), JSON, r, "#responseHeader[X-Ver],isnotnull",
                "#responseHeader[X-None],isnull", "#responseCookie[sid],isnotblank", "#responseCookie[nope],isnull"));
        fails(run(new JSONResponseValidator(), JSON, r, "#responseHeader[X-None],isnotnull"), "#responseHeader[X-None]");
    }

    @Test
    void aBareHeaderOrCookieChecksThatItExists() {
        FakeResponse r = new FakeResponse().header("X-Ver", "v2.5");
        passes(run(new JSONResponseValidator(), JSON, r, "#responseHeader[X-Ver]"));
        fails(run(new JSONResponseValidator(), JSON, r, "#responseHeader[X-None]"), "X-None");
    }

    @Test
    void aMissingNodeWithAnOperatorFailsAsNotFound() {
        fails(json("user.missing,==,x"), "user.missing");
        fails(json("user.missing,!=,x"), "user.missing");
    }

    @Test
    void theExpectedValueKeepsItsCommas() {
        passes(json("csv,==,a,b,c", "ver,regex,v[0-9]{1,2}\\.[0-9]"));
        fails(json("csv,==,a"), "csv");
    }

    @Test
    void variablesInTheExpectedValueAreResolvedBeforeTheCompare() {
        // expectedNodes are templated by the executor before validate(); validate compares literally
        passes(json("user.name,==,ann"));
        fails(json("user.name,==,${name}"), "user.name");
    }

    @Test
    void noContentResponsesCheckHeadersCookiesAndOperatorEntries() {
        NoContentResponseValidator v = new NoContentResponseValidator();
        FakeResponse r = new FakeResponse().header("Content-Length", "100").header("Set-Cookie", "sid=abc");
        TestCaseReport ok = run(v, null, r, "anything", "#responseHeader[Content-Length],>,99",
                "#responseCookie[sid],==,abc", "body.path,isnull");
        passes(ok);
        assertThat(v.nodeCheckFailed(ok)).isFalse();
        TestCaseReport hdr = run(v, null, r, "#responseHeader[Content-Length],==,5");
        fails(hdr, "#responseHeader[Content-Length]", "but was:<100>");
        assertThat(v.nodeCheckFailed(hdr)).as("the executor keeps this failure").isTrue();
        assertThat(v.nodeCheckFailed(hdr)).as("reported once").isFalse();
        fails(run(v, null, r, "id,==,x"), "id");
        fails(run(v, null, r, "#responseHeader[X-None]"), "X-None");
    }

    @Test
    void noContentInLegacyModeStillIgnoresEveryEntry() {
        cfg.setAssertLegacyExistsOnly(true);
        NoContentResponseValidator v = new NoContentResponseValidator();
        TestCaseReport rep = run(v, null, new FakeResponse(), "id,==,x", "#responseHeader[X-None],==,1");
        passes(rep);
        assertThat(v.nodeCheckFailed(rep)).isFalse();
    }

    @Test
    void textValuesKeepTheirEqualsSignsAndASinglePairIsRead() {
        passes(run(new TextResponseValidator(), "token=abc==&x=1", new FakeResponse(), "token,==,abc==", "x,==,1"));
        passes(run(new TextResponseValidator(), "a=1", new FakeResponse(), "a,==,1"));
    }

    @Test
    void equalityIsNumericWhenBothSidesAreNumbers() {
        // JSON reads 1.50 as 1.5 and 1e3 as 1000.0; == compares the numbers
        String body = "{\"a\":1.50,\"b\":1e3,\"s\":\"007\",\"o\":{\"k\":1}}";
        passes(run(new JSONResponseValidator(), body, new FakeResponse(), "a,==,1.50", "a,==,1.5", "b,==,1000",
                "s,==,7", "s,!=,8", "o,==,{k=1}"));
        fails(run(new JSONResponseValidator(), body, new FakeResponse(), "a,!=,1.5"), "a");
        fails(run(new JSONResponseValidator(), body, new FakeResponse(), "s,==,07x"), "s");
    }

    // ---- opt-out ----------------------------------------------------------------------------------------------------

    @Test
    void theLegacyConfigFieldRestoresExistsOnly() {
        cfg.setAssertLegacyExistsOnly(true);
        passes(json("user.name,==,bob", "id,>,100"));
        fails(json("user.missing,==,x"), "user.missing");
        // header comparisons always compared, legacy or not
        fails(run(new JSONResponseValidator(), JSON, new FakeResponse().header("X-Ver", "v2.5"),
                "#responseHeader[X-Ver],==,v9"), "#responseHeader[X-Ver]");
    }

    @Test
    void theLegacySystemPropertyRestoresExistsOnly() {
        System.setProperty(PROP, "true");
        passes(json("user.name,==,bob"));
        System.setProperty(PROP, "false");
        fails(json("user.name,==,bob"), "user.name");
    }

    @Test
    void theDefaultIsToCompare() {
        assertThat(cfg.getAssertLegacyExistsOnly()).isNull();
        assertThat(ResponseValidator.legacyExistsOnly(cfg)).isFalse();
        assertThat(ResponseValidator.legacyExistsOnly(null)).isFalse();
        cfg.setAssertLegacyExistsOnly(false);
        assertThat(ResponseValidator.legacyExistsOnly(cfg)).isFalse();
    }

    // ---- parsing, messages, secrets -------------------------------------------------------------------------------

    @Test
    void parsingKeepsTheValueAndRejectsMalformedEntries() {
        ResponseValidator v = new JSONResponseValidator();
        assertThat(v.getNodeProperties("a,==,b,c", true)).containsExactly("a", "==", "b,c");
        assertThat(v.getNodeProperties("a,==,", true)).containsExactly("a", "==", "");
        assertThat(v.getNodeProperties("a,==,b,c")).as("legacy split unchanged").containsExactly("a", "==", "b");
        fails(json("user.name,=="), "No value to compare");
        fails(json("user.name,isnull,x"), "takes no value");
        passes(json("user.email,==,"));
    }

    @Test
    void anInvalidRegexIsANodeFailureNotACrash() {
        fails(json("ver,regex,(v"), "Invalid regex for ver");
    }

    @Test
    void theFailureMessageNamesOperatorExpectedAndActual() {
        TestCaseReport rep = json("id,>=,8");
        assertThat(rep.getError()).isEqualTo("Node validation failed for id (>= <8>), but was:<7>");
        assertThat(json("user.name,isnull").getError()).isEqualTo("Node validation failed for user.name (isnull), but was:<ann>");
    }

    @Test
    void aRegisteredSecretNeverReachesTheFailureMessage() {
        String secret = "s3cr3t-187b-" + java.util.UUID.randomUUID();
        com.gatf.secret.Redactor.register(secret);
        String body = "{\"token\":\"" + secret + "\"}";
        TestCaseReport eq = run(new JSONResponseValidator(), body, new FakeResponse(), "token,==,other-value");
        TestCaseReport ne = run(new JSONResponseValidator(), body, new FakeResponse(), "token,!=," + secret);
        TestCaseReport un = run(new JSONResponseValidator(), body, new FakeResponse(), "token,isnull");
        for (TestCaseReport r : java.util.List.of(eq, ne, un)) {
            assertThat(r.getStatus()).isEqualTo("Failed");
            assertThat(r.getError()).doesNotContain(secret).contains("***");
        }
    }
}
