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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.executor.SingleTestCaseExecutor;
import com.gatf.executor.executor.TestCaseExecutorUtil;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.selenium.Command;

/**
 * Δ164 R2: graphql API cases through the real executor (WorkflowContextHandler → TestCaseExecutorUtil → response
 * validators) against the in-process fixture server: XML/JSON case model, templating, errors, dataNodes, schema check,
 * persisted queries, masking, and plain cases left alone.
 */
class GraphQLCaseExecutionTest {

    @TempDir
    Path tmp;
    GraphQLFixture fx;
    AcceptanceTestContext ctx;
    TestCaseExecutorUtil util;

    @BeforeEach
    void setUp() throws Exception {
        fx = new GraphQLFixture();
        GraphQLSchema.clear();
        Files.createDirectories(tmp.resolve("tests"));
        Path cfgSrc = Paths.get("src/test/resources/codegen-corpus/gatf-config.xml");
        if (!Files.exists(cfgSrc)) cfgSrc = Paths.get("alldep-jar/src/test/resources/codegen-corpus/gatf-config.xml");
        Files.copy(cfgSrc, tmp.resolve("gatf-config.xml"), StandardCopyOption.REPLACE_EXISTING);
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        config.setBaseUrl(fx.url.substring(0, fx.url.lastIndexOf('/')));
        ctx = new AcceptanceTestContext();
        ctx.setGatfExecutorConfig(config);
        ctx.validateAndInit(true, false);
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
        util = new TestCaseExecutorUtil(ctx);
    }

    @AfterEach
    void tearDown() {
        fx.close();
    }

    List<TestCase> xml(String xml) throws Exception {
        return WorkflowContextHandler.XOM.readValue(xml, new TypeReference<List<TestCase>>() { });
    }

    TestCaseReport run(TestCase tc) {
        tc.setSourcefileName("graphql-cases.xml");   // as TestCaseFinder and the executor set them for a loaded case
        if (tc.getSimulationNumber() == null) tc.setSimulationNumber(0);
        if (tc.getBaseUrl() == null) tc.setBaseUrl(ctx.getGatfExecutorConfig().getBaseUrl());
        tc.validate(ctx.getHttpHeaders(), ctx.getGatfExecutorConfig().getBaseUrl());
        return new SingleTestCaseExecutor().execute(tc, util).get(0);
    }

    static String gql(String inner) {
        return "<TestCases><TestCase name=\"g\" method=\"POST\"><url>graphql</url><expectedResCode>200</expectedResCode><graphql>" + inner
                + "</graphql></TestCase></TestCases>";
    }

    @Test
    void aCaseAgainstTheFixturePasses() throws Exception {
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "userId", "1");
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "id", "999");   // a workflow var named like the GraphQL variable
        TestCase tc = xml(gql("<query><![CDATA[query U($id: ID!) { user(id: $id) { id name roles } }]]></query>"
                + "<variables><![CDATA[{\"id\": \"${userId}\"}]]></variables><operationName>U</operationName>"
                + "<dataNodes><dataNodes>user.name == Alice</dataNodes><dataNodes>user.roles contains admin</dataNodes></dataNodes>")).get(0);
        tc.getExpectedNodes().add("$.data.user.id");
        tc.getWorkflowContextParameterMap().put("uname", "$.data.user.name");
        TestCaseReport r = run(tc);
        assertEquals("Success", r.getStatus(), r.getError() + "\n" + r.getErrorText());
        JsonNode sent = fx.bodies.get(0);
        assertEquals("query U($id: ID!) { user(id: $id) { id name roles } }", sent.get("query").asText());   // $id untouched despite ${id}=999
        assertEquals("1", sent.at("/variables/id").asText());
        assertEquals("application/json", fx.headers.get(0).get("Content-Type").get(0));
        assertEquals("Alice", ctx.getWorkflowContextHandler().getSuiteWorkflowContext(tc).get("uname"));
    }

    @Test
    void aSchemaViolatingQueryFailsWithTheGraphQLErrorSurfaced() throws Exception {
        TestCaseReport r = run(xml(gql("<query><![CDATA[{ user(id: \"1\") { salary } }]]></query>")).get(0));
        assertEquals("Failed", r.getStatus());
        assertEquals(GraphQLCase.FAILURE_REASON, r.getFailureReason());
        assertTrue(r.getError().contains("GraphQL errors: Cannot query field \"salary\" on type \"User\". (code GRAPHQL_VALIDATION_FAILED)"), r.getError());
        assertTrue(r.getErrorText().contains("Cannot query field"), r.getErrorText());
        assertEquals(200, r.getResponseStatusCode());
    }

    @Test
    void graphqlOverHttp400KeepsBothFailures() throws Exception {
        fx.validationStatus = 400;
        TestCaseReport r = run(xml(gql("<query><![CDATA[{ user(id: \"1\") { salary } }]]></query>")).get(0));
        assertEquals("Failed", r.getStatus());
        assertEquals("InvalidStatusCode", r.getFailureReason());
        assertTrue(r.getError().contains("Expected status code 200 but got 400"), r.getError());
        assertTrue(r.getError().contains("Cannot query field \"salary\""), r.getError());
    }

    @Test
    void expectedErrorsAndErrorsContain() throws Exception {
        assertEquals("Success", run(xml(gql("<query>{ secret }</query><errorsContain><errorsContain>Not authorised</errorsContain></errorsContain>")).get(0)).getStatus());
        TestCaseReport none = run(xml(gql("<query>{ viewer { login } }</query><expectErrors>true</expectErrors>")).get(0));
        assertEquals("Failed", none.getStatus());
        assertTrue(none.getError().contains("expected GraphQL errors, got none"));
        TestCaseReport data = run(xml(gql("<query>{ viewer { login } }</query><dataNodes><dataNodes>viewer.login == someone</dataNodes></dataNodes>")).get(0));
        assertEquals("Failed", data.getStatus());
        assertEquals("data.viewer.login is octocat, expected someone", data.getError());
    }

    @Test
    void jsonCasesTakeVariablesAsAnObjectAndCastsWork() throws Exception {
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "qty", "4");
        List<TestCase> cases = WorkflowContextHandler.OM.readValue("[{\"name\":\"c\",\"method\":\"POST\",\"url\":\"graphql\",\"graphql\":{"
                + "\"query\":\"mutation C($qty: Int!) { createOrder(qty: $qty) { id } }\",\"variables\":{\"qty\":\"${qty}::int\"},"
                + "\"dataNodes\":[\"createOrder.id == o-4\"]}}]", new TypeReference<List<TestCase>>() { });
        TestCaseReport r = run(cases.get(0));
        assertEquals("Success", r.getStatus(), r.getError());
        assertTrue(fx.bodies.get(0).at("/variables/qty").isInt());
    }

    @Test
    void schemaCheckAndPersistedQueriesThroughTheExecutor() throws Exception {
        TestCaseReport bad = run(xml(gql("<query>{ users { id } }</query><schemaCheck>true</schemaCheck>")).get(0));
        assertEquals("Failed", bad.getStatus());
        assertTrue(bad.getError().contains("schemaCheck: field 'users' is not on the query type"), bad.getError());
        TestCaseReport ok = run(xml(gql("<query>{ viewer { login } }</query><schemaCheck>true</schemaCheck><persisted>true</persisted>")).get(0));
        assertEquals("Success", ok.getStatus(), ok.getError());
        assertEquals(1, fx.introspections.get());   // cached for the run
        assertTrue(ok.getRequestContent().contains("\"query\""), ok.getRequestContent());   // the retried body is what the report shows
        int n = fx.bodies.size();
        assertFalse(fx.bodies.get(n - 2).has("query"));
        assertTrue(fx.bodies.get(n - 1).has("query"));
    }

    @Test
    void getIsRefusedAndBlankElementsLeaveThePlainCaseAlone() throws Exception {
        TestCase get = xml(gql("<query>{ viewer { login } }</query>").replace("method=\"POST\"", "method=\"GET\"")).get(0);
        TestCaseReport r = run(get);
        assertEquals("Failed", r.getStatus());
        assertTrue(r.getError().contains("graphql cases are sent with method POST"), r.getError());
        assertTrue(fx.bodies.isEmpty());

        TestCase plain = xml("<TestCases><TestCase name=\"p\" method=\"POST\"><url>graphql</url><headers><Content-Type>application/json</Content-Type></headers>"
                + "<content><![CDATA[{\"query\":\"{ viewer { login } }\"}]]></content><graphql/></TestCase></TestCases>").get(0);
        assertFalse(GraphQLCase.active(plain));
        TestCaseReport pr = run(plain);
        assertEquals("Success", pr.getStatus(), pr.getError());
        assertEquals("{ viewer { login } }", fx.bodies.get(0).get("query").asText());
    }

    @Test
    void credentialVariablesAreMaskedInTheReport() throws Exception {
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "pw", "hunter2-secret");
        TestCaseReport r = run(xml(gql("<query><![CDATA[query L($password: String) { echo(p: $password) }]]></query>"
                + "<variables><![CDATA[{\"password\": \"${pw}\"}]]></variables>")).get(0));
        assertEquals("Failed", r.getStatus());
        assertEquals("hunter2-secret", fx.bodies.get(0).at("/variables/password").asText());
        for (String s : new String[] { r.getRequestContent(), r.getCurlCmd(), r.getError(), r.getErrorText(), r.getResponseContent() }) {
            assertNotNull(s);
            assertFalse(s.contains("hunter2-secret"), s);
        }
        assertTrue(r.getRequestContent().contains(GraphQLRedact.MASK));
    }

    /** Verifier M3: the network-error and abort paths never reach check(), yet keep no secret either. */
    @Test
    void credentialsAreMaskedOnErrorAndAbortPaths() throws Exception {
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "pw", "hunter2-secret");
        String inner = "<query><![CDATA[query L($password: String) { viewer { login } }]]></query><variables><![CDATA[{\"password\": \"${pw}\"}]]></variables>";
        TestCase abort = xml(gql(inner).replace("<expectedResCode>200</expectedResCode>",
                "<expectedResCode>201</expectedResCode><abortOnInvalidStatusCode>true</abortOnInvalidStatusCode>")).get(0);
        assertTrue(abort.isAbortOnInvalidStatusCode());
        TestCaseReport a = run(abort);
        assertEquals("InvalidStatusCode", a.getFailureReason());
        assertFalse(a.getRequestContent().contains("hunter2-secret"), a.getRequestContent());
        assertFalse(a.getCurlCmd().contains("hunter2-secret"), a.getCurlCmd());
        fx.close();   // network error
        TestCaseReport n = run(xml(gql(inner)).get(0));
        assertEquals("Failed", n.getStatus());
        assertFalse(n.getRequestContent().contains("hunter2-secret"), n.getRequestContent());
        assertFalse(n.getCurlCmd().contains("hunter2-secret"), n.getCurlCmd());
        assertTrue(n.getRequestContent().contains(GraphQLRedact.MASK));
    }

    /** Verifier M2: load engines send getContent() and skip GraphQL checks, so a graphql case with a load engine is refused. */
    @Test
    void aLoadEngineIsRefusedClearly() throws Exception {
        TestCase tc = xml(gql("<query>{ viewer { login } }</query>").replace("<url>graphql</url>",
                "<url>graphql</url><perfConfig><type>wperfk</type></perfConfig>")).get(0);
        TestCaseReport r = run(tc);
        assertEquals("Failed", r.getStatus());
        assertTrue(r.getError().contains("graphql cases cannot run under a load engine yet"), r.getError());
        assertTrue(fx.bodies.isEmpty());
    }

    /** Verifier minor 2: a reused case object starts each execution clean (no stale retry flag or findings). */
    @Test
    void aReusedCaseStartsEachRunClean() throws Exception {
        TestCase tc = xml(gql("<query>{ viewer { login } }</query><persisted>true</persisted>")).get(0);
        TestCaseReport first = run(tc);
        assertTrue(first.getRequestContent().contains("\"query\""));
        TestCaseReport second = run(tc);   // the server knows the hash now: no retry
        assertEquals("Success", second.getStatus(), second.getError());
        assertEquals(3, fx.bodies.size());
        assertFalse(second.getRequestContent().contains("\"query\""), second.getRequestContent());
    }

    @Test
    void theCaseModelRoundTripsThroughXmlAndCopies() throws Exception {
        TestCase tc = xml(gql("<query><![CDATA[{ a(x: \"<b>\") }]]></query><variables><![CDATA[{\"k\": \"v\"}]]></variables><persisted>true</persisted>"
                + "<errorsContain><errorsContain>e1</errorsContain></errorsContain>")).get(0);
        String out = WorkflowContextHandler.XOM.writeValueAsString(tc);
        assertTrue(out.contains("<graphql>"), out);
        assertTrue(out.contains("CDATA[{ a(x: \"<b>\") }]]"), out);
        assertFalse(out.contains("firstBody") || out.contains("schemaFindings") || out.contains("blank"), out);
        TestCase back = WorkflowContextHandler.XOM.readValue(out, TestCase.class);
        assertEquals("{ a(x: \"<b>\") }", back.getGraphql().getQuery());
        assertEquals("{\"k\": \"v\"}", back.getGraphql().getVariables());
        assertTrue(back.getGraphql().isPersisted());
        assertEquals("e1", back.getGraphql().getErrorsContain().get(0));
        TestCase copy = new TestCase(back);
        assertTrue(copy.getGraphql() != back.getGraphql());
        assertEquals(back.getGraphql().getQuery(), copy.getGraphql().getQuery());
        String json = WorkflowContextHandler.OM.writeValueAsString(back);
        assertTrue(json.contains("\"graphql\":{\"query\""), json);
        assertNull(xml("<TestCases><TestCase name=\"x\" method=\"GET\"><url>u</url></TestCase></TestCases>").get(0).getGraphql());
        String s = new String(Files.readAllBytes(tmp.resolve("gatf-config.xml")), StandardCharsets.UTF_8);
        assertTrue(s.contains("gatf-execute-config"));
    }
}
