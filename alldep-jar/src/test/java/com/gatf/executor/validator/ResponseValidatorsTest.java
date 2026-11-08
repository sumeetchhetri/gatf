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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.GatfResponse;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.xml.parsers.DocumentBuilderFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.w3c.dom.Document;
import org.w3c.dom.Node;

/**
 * Δ187: the five response validators through their public entry point
 * {@link ResponseValidator#validate}: node presence, header/cookie comparisons, operator parsing,
 * workflow captures (node, header, cookie, mapped value/count, functions), logical validations and
 * auth-token extraction. No network: the response is a fake {@link GatfResponse}.
 */
class ResponseValidatorsTest {

    AcceptanceTestContext ctx;
    GatfExecutorConfig cfg;

    @BeforeEach
    void context() {
        cfg = new GatfExecutorConfig();
        ctx = new AcceptanceTestContext(cfg, getClass().getClassLoader());
        ctx.getWorkflowContextHandler().initializeSuiteContext(1);
    }

    static final class FakeResponse implements GatfResponse {
        final Map<String, List<String>> headers = new LinkedHashMap<>();

        FakeResponse header(String n, String v) {
            headers.computeIfAbsent(n, k -> new ArrayList<>()).add(v);
            return this;
        }

        public int code() { return 200; }
        public String header(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet())
                if (e.getKey().equalsIgnoreCase(name)) return e.getValue().get(0);
            return null;
        }
        public List<String> headers(String name) {
            for (Map.Entry<String, List<String>> e : headers.entrySet())
                if (e.getKey().equalsIgnoreCase(name)) return e.getValue();
            return new ArrayList<>();
        }
        public Map<String, List<String>> headersMultimap() { return headers; }
        public String bodyString() { return ""; }
        public void closeBody() { }
    }

    private static TestCase tc(String... nodes) {
        TestCase t = new TestCase();
        t.setName("t");
        t.setUrl("/x");
        t.setSimulationNumber(0);   // a run always sets it; getGlobalSuiteAndTestLevelParameters unboxes it
        t.setAexpectedNodes(new ArrayList<>(Arrays.asList(nodes)));
        return t;
    }

    private static TestCaseReport report(String body, FakeResponse r) {
        TestCaseReport rep = new TestCaseReport();
        rep.setResponseContent(body);
        rep.setResHeaders(r.headers);
        return rep;
    }

    private TestCaseReport run(ResponseValidator v, TestCase t, String body, FakeResponse r) {
        TestCaseReport rep = report(body, r);
        v.validate(r, t, rep, ctx);
        return rep;
    }

    private Map<String, String> vars(TestCase t) {
        return ctx.getWorkflowContextHandler().getSuiteWorkflowContext(t);
    }

    static final String JSON = "{\"id\":7,\"user\":{\"name\":\"ann\"},\"items\":[{\"k\":\"a\",\"v\":\"1\"},{\"k\":\"b\",\"v\":\"2\"}],\"n\":2}";

    // ---- JSON ----------------------------------------------------------------------------------

    @Test
    void jsonNodesThatExistPass() {
        TestCaseReport rep = run(new JSONResponseValidator(), tc("id", "user.name", "$.items[1].k"), JSON, new FakeResponse());
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
    }

    @Test
    void aMissingJsonNodeFailsWithItsName() {
        TestCaseReport rep = run(new JSONResponseValidator(), tc("id", "user.email"), JSON, new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getFailureReason()).isEqualTo("NodeValidationFailed");
        assertThat(rep.getError()).contains("user.email");
    }

    @Test
    void headerComparisonsUseEveryOperator() {
        FakeResponse r = new FakeResponse().header("X-Ver", "v2.5").header("Content-Type", "application/json");
        TestCase t = tc("#responseHeader[X-Ver],==,v2.5", "#responseHeader[X-Ver],!=,v3",
                "#responseHeader[X-Ver],startswith,v2", "#responseHeader[X-Ver],endswith,.5",
                "#responseHeader[X-Ver],contains,2.", "#responseHeader[X-Ver],regex,v\\d\\.\\d");
        TestCaseReport rep = run(new JSONResponseValidator(), t, JSON, r);
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
    }

    @Test
    void aFailingHeaderComparisonFails() {
        FakeResponse r = new FakeResponse().header("X-Ver", "v2.5");
        TestCaseReport rep = run(new JSONResponseValidator(), tc("#responseHeader[X-Ver],==,v9"), JSON, r);
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getError()).contains("#responseHeader[X-Ver]");
        TestCaseReport missing = run(new JSONResponseValidator(), tc("#responseHeader[X-None],==,1"), JSON, r);
        assertThat(missing.getError()).contains("Specified header not found - X-None");
    }

    @Test
    void cookiesSetByTheSameResponseAreComparableAndCapturable() {
        // Δ187 fix: cookies are stored before checks/captures run (they used to be stored after)
        FakeResponse r = new FakeResponse().header("Set-Cookie", "sid=abc; Path=/");
        TestCase t = tc("#responseCookie[sid],==,abc");
        t.getWorkflowContextParameterMap().put("session", "#responseCookie[sid]");
        TestCaseReport rep = run(new JSONResponseValidator(), t, JSON, r);
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
        assertThat(vars(t)).containsEntry("session", "abc");
        assertThat(ctx.getWorkflowContextHandler().getCookie(t, "sid")).isEqualTo("abc");
    }

    @Test
    void anUnknownOperatorOrTooManyPartsIsRejected() {
        TestCaseReport bad = run(new JSONResponseValidator(), tc("#responseHeader[X],~~,1"), JSON, new FakeResponse());
        assertThat(bad.getError()).startsWith("Invalid comparison operator");
        ResponseValidator v = new JSONResponseValidator();
        assertThatThrownBy(() -> v.getNodeProperties("a,b")).hasMessageContaining("isnull, isnotnull");
        assertThat(v.getNodeProperties("a,==,b,c")).containsExactly("a", "==", "b");
        assertThat(v.getNodeProperties("a")).containsExactly("a");
        assertThat(v.getNodeProperties("a,isnull")).containsExactly("a", "isnull");
    }

    @Test
    void providerValidationNeedsThreePathElementsAndAKnownProvider() {
        TestCaseReport shortPath = run(new JSONResponseValidator(), tc("#providerValidation[p.0],==,1"), JSON, new FakeResponse());
        assertThat(shortPath.getError()).contains("Invalid nomenclature");
        TestCaseReport unknown = run(new JSONResponseValidator(), tc("#providerValidation[nope.0.x],==,1"), JSON, new FakeResponse());
        assertThat(unknown.getError()).contains("Provider not found - nope");
    }

    @Test
    void validationAndWorkflowFunctionNamesAreRecognised() {
        ResponseValidator v = new JSONResponseValidator();
        assertThat(v.hasValidationFunction("#providerValidation[a.0.b]")).isTrue();
        assertThat(v.hasValidationFunction("#liveProviderValidation[a.0.b]")).isTrue();
        assertThat(v.hasValidationFunction("#responseHeader[x]")).isTrue();
        assertThat(v.hasValidationFunction("#responseCookie[x]")).isTrue();
        assertThat(v.hasValidationFunction("#responseHeader[x")).isFalse();
        assertThat(v.hasValidationFunction(null)).isFalse();
        assertThat(v.hasWorkflowFunction("#responseMappedValue[$ a]")).isTrue();
        assertThat(v.hasWorkflowFunction("#responseMappedCount[$.n]")).isTrue();
        assertThat(v.hasWorkflowFunction("plain")).isFalse();
    }

    @Test
    void jsonCapturesNodesHeadersMappedValuesCountsAndFunctions() {
        FakeResponse r = new FakeResponse().header("X-Req", "r-1");
        TestCase t = tc();
        Map<String, String> wf = t.getWorkflowContextParameterMap();
        wf.put("uid", "id");
        wf.put("uname", "user.name");
        wf.put("req", "#responseHeader[X-Req]");
        wf.put("rows", "#responseMappedValue[$.items k,v]");
        wf.put("cnt", "#responseMappedCount[$.n]");
        wf.put("word", "#alpha(6)");
        wf.put("num", "#number");          // Δ187 fix: a bare function NPE'd (groupCount()==1 is always true)
        wf.put("bool", "#boolean");
        TestCaseReport rep = run(new JSONResponseValidator(), t, JSON, r);
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
        assertThat(vars(t)).containsEntry("uid", "7").containsEntry("uname", "ann").containsEntry("req", "r-1");
        assertThat(vars(t).get("word")).matches("[A-Za-z]{6}");
        assertThat(vars(t).get("num")).matches("-?\\d+");
        assertThat(vars(t).get("bool")).isIn("true", "false");
        List<Map<String, String>> rows = ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "rows");
        assertThat(rows).hasSize(2);
        assertThat(rows.get(1)).containsEntry("k", "b").containsEntry("v", "2");
        assertThat(ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "cnt")).hasSize(2);
    }

    @Test
    void aCaptureOfAMissingNodeOrAnUnknownFunctionFails() {
        TestCase t = tc();
        t.getWorkflowContextParameterMap().put("x", "no.such.node");
        assertThat(run(new JSONResponseValidator(), t, JSON, new FakeResponse()).getError())
                .contains("Workflow json variable no.such.node is null");
        TestCase f = tc();
        f.getWorkflowContextParameterMap().put("x", "#nosuchfn");
        assertThat(run(new JSONResponseValidator(), f, JSON, new FakeResponse()).getError())
                .contains("is not valid");
        TestCase c = tc();
        c.getWorkflowContextParameterMap().put("x", "#responseMappedCount[$.user.name]");
        assertThat(run(new JSONResponseValidator(), c, JSON, new FakeResponse()).getError())
                .contains("derived value should be number");
    }

    @Test
    void logicalValidationsSeeCapturedAndScenarioVariables() {
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "who", "ann");
        TestCase t = tc();
        t.setLogicalValidations(new ArrayList<>(List.of("$who == \"ann\"", "$row == \"r1\"")));
        ResponseValidator.validateLogicalConditions(t, ctx, Map.of("row", "r1"));
        t.setLogicalValidations(new ArrayList<>(List.of("$who == \"bob\"")));
        assertThatThrownBy(() -> ResponseValidator.validateLogicalConditions(t, ctx, null))
                .hasMessageContaining("Logical Validation failed for ($who == \"bob\")");
    }

    @Test
    void onAPlainCaseAFalseLogicalValidationFails() {
        // Δ231 (was DELTA-187 finding V4): validate() keyed the check on repeatScenarios == null, but TestCase defaults
        // it to an empty list, so a copied or directly run plain case never evaluated them
        ctx.getWorkflowContextHandler().addSuiteLevelParameter(0, "who", "ann");
        TestCase t = tc();
        t.setLogicalValidations(new ArrayList<>(List.of("$who == \"ann\"", "$who == \"bob\"")));
        assertThat(t.getRepeatScenarios()).isEmpty();
        TestCaseReport rep = run(new JSONResponseValidator(), t, JSON, new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getFailureReason()).isEqualTo("NodeValidationFailed");
        assertThat(rep.getError()).isEqualTo("Logical Validation failed for ($who == \"bob\") with $who = \"ann\"");
        t.setRepeatScenarios(null);
        assertThat(run(new JSONResponseValidator(), t, JSON, new FakeResponse()).getStatus()).isEqualTo("Failed");
        // a copy, as repeated runs and concurrent users make
        assertThat(run(new JSONResponseValidator(), new TestCase(t), JSON, new FakeResponse()).getStatus()).isEqualTo("Failed");
        t.setLogicalValidations(new ArrayList<>(List.of("$who == \"ann\"")));
        assertThat(run(new JSONResponseValidator(), t, JSON, new FakeResponse()).getStatus()).isEqualTo("Success");
    }

    @Test
    void aDataProviderRowIsLeftToTheScenarioExecutor() {
        // the scenario executor sets the row's variables and checks the validations itself, with them
        TestCase t = tc();
        t.setLogicalValidations(new ArrayList<>(List.of("$uname == \"x1\"")));
        t.setCurrentScenarioVariables(Map.of("uname", "x2"));
        assertThat(run(new JSONResponseValidator(), t, JSON, new FakeResponse()).getStatus()).isEqualTo("Success");
        assertThatThrownBy(() -> ResponseValidator.validateLogicalConditions(t, ctx, t.getCurrentScenarioVariables()))
                .isInstanceOf(LogicalValidations.Failure.class)
                .hasMessage("Logical Validation failed for ($uname == \"x1\") with $uname = \"x2\"");
    }

    @Test
    void aNoContentResponseKeepsItsLogicalFailure() {
        // Δ231: the executor sets Success after NoContentResponseValidator unless nodeCheckFailed says otherwise
        NoContentResponseValidator v = new NoContentResponseValidator();
        TestCase t = tc();
        t.setLogicalValidations(new ArrayList<>(List.of("1 == 2")));
        TestCaseReport rep = run(v, t, null, new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(v.nodeCheckFailed(rep)).isTrue();
        assertThat(v.nodeCheckFailed(rep)).as("reported once").isFalse();
        t.setLogicalValidations(new ArrayList<>(List.of("1 == 1")));
        TestCaseReport ok = run(v, t, null, new FakeResponse());
        assertThat(ok.getStatus()).isEqualTo("Success");
        assertThat(v.nodeCheckFailed(ok)).isFalse();
    }

    @Test
    void theAuthCaseStoresItsTokenFromHeaderCookieOrBody() {
        cfg.setAuthEnabled(true);
        cfg.setAuthUrl("/login");
        TestCase login = tc();
        login.setUrl("/login");

        cfg.setAuthExtractAuth("X-Token,header,tok");
        run(new JSONResponseValidator(), login, JSON, new FakeResponse().header("X-Token", "h-1"));
        assertThat(ctx.getSessionIdentifier(login)).isEqualTo("h-1");
        assertThat(vars(login)).containsEntry("tok", "h-1");

        cfg.setAuthExtractAuth("sid,cookie,tok");
        run(new JSONResponseValidator(), login, JSON, new FakeResponse().header("Set-Cookie", "sid=c-2"));
        assertThat(ctx.getSessionIdentifier(login)).isEqualTo("c-2");

        cfg.setAuthExtractAuth("user.name,json,tok");
        run(new JSONResponseValidator(), login, JSON, new FakeResponse());
        assertThat(ctx.getSessionIdentifier(login)).isEqualTo("ann");

        cfg.setAuthExtractAuth("X-Missing,header,tok");
        TestCaseReport rep = run(new JSONResponseValidator(), login, JSON, new FakeResponse());
        assertThat(rep.getError()).contains("Authentication token not found for header (X-Missing)");
    }

    @Test
    void invalidJsonIsAFailureNotACrash() {
        TestCaseReport rep = run(new JSONResponseValidator(), tc("id"), "{not json", new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Failed");
    }

    // ---- XML -----------------------------------------------------------------------------------

    static final String XML = "<root><count>2</count><item id=\"a1\"><name>x</name></item><item id=\"a2\"><name>y</name></item>"
            + "<note><![CDATA[c-data]]></note></root>";

    @Test
    void xmlDottedPathsResolveAndCapture() {
        TestCase t = tc("root.item.name", "root.count");
        Map<String, String> wf = t.getWorkflowContextParameterMap();
        wf.put("first", "root.item.name");
        wf.put("items", "#responseMappedValue[root.item name]");
        wf.put("cnt", "#responseMappedCount[root.count]");
        TestCaseReport rep = run(new XMLResponseValidator(), t, XML, new FakeResponse());
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
        assertThat(vars(t)).containsEntry("first", "x");
        assertThat(ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "cnt")).hasSize(2);
        assertThat(ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "items")).hasSize(2);
    }

    @Test
    void aMissingXmlNodeFails() {
        TestCaseReport rep = run(new XMLResponseValidator(), tc("root.nothing"), XML, new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getError()).contains("root.nothing");
    }

    @Test
    void xmlNodeValueReadsTextAttributeCdataAndElement() throws Exception {
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(XML.getBytes(StandardCharsets.UTF_8)));
        Node item = d.getElementsByTagName("item").item(0);
        assertThat(ResponseValidator.getXMLNodeValue(item.getAttributes().getNamedItem("id"))).isEqualTo("a1");
        Node name = d.getElementsByTagName("name").item(0);
        assertThat(ResponseValidator.getXMLNodeValue(name)).isEqualTo("x");
        assertThat(ResponseValidator.getXMLNodeValue(name.getFirstChild())).isEqualTo("x");
        assertThat(ResponseValidator.getXMLNodeValue(d.getElementsByTagName("note").item(0))).isEqualTo("c-data");
        assertThat(ResponseValidator.getXMLNodeValue(item)).as("element whose first child is an element").isNull();
        assertThat(ResponseValidator.getXMLNodeValue(null)).isNull();
    }

    // ---- Text / NoContent ----------------------------------------------------------------------

    @Test
    void textResponsesAreReadAsFormPairs() {
        TestCase t = tc("b");
        t.getWorkflowContextParameterMap().put("bv", "b");
        TestCaseReport rep = run(new TextResponseValidator(), t, "a=1&b=two", new FakeResponse());
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
        assertThat(vars(t)).containsEntry("bv", "two");
        assertThat(run(new TextResponseValidator(), tc("c"), "a=1&b=two", new FakeResponse()).getStatus()).isEqualTo("Failed");
        assertThat(run(new TextResponseValidator(), tc("a"), "a=1", new FakeResponse()).getStatus())
                .as("Δ187b: a single pair (no '&') is parsed").isEqualTo("Success");
    }

    @Test
    void noContentIgnoresNodesButStillRunsCaptures() {
        TestCaseReport rep = run(new NoContentResponseValidator(), tc("anything"), null, new FakeResponse());
        assertThat(rep.getStatus()).isEqualTo("Success");
        TestCase t = tc();
        t.getWorkflowContextParameterMap().put("x", "#alphanum(4)");
        assertThat(run(new NoContentResponseValidator(), t, null, new FakeResponse()).getStatus()).isEqualTo("Success");
        assertThat(vars(t).get("x")).matches("[A-Za-z0-9]{4}");
    }

    // ---- SOAP ----------------------------------------------------------------------------------

    static final String SOAP = "<soap:Envelope xmlns:soap=\"http://schemas.xmlsoap.org/soap/envelope/\"><soap:Body>"
            + "<GetUserResponse><GetUserResult><id>9</id><row><n>p</n></row><row><n>q</n></row><total>2</total>"
            + "</GetUserResult></GetUserResponse></soap:Body></soap:Envelope>";

    @Test
    void soapHelpersFindEnvelopePartsCaseInsensitively() throws Exception {
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(SOAP.getBytes(StandardCharsets.UTF_8)));
        assertThat(SOAPResponseValidator.getLocalNodeName("soap:Body")).isEqualTo("Body");
        assertThat(SOAPResponseValidator.getLocalNodeName("Body")).isEqualTo("Body");
        Node env = SOAPResponseValidator.getNodeByNameCaseInsensitive(d.getFirstChild(), "envelope");
        Node body = SOAPResponseValidator.getNodeByNameCaseInsensitive(env, "BODY");
        assertThat(body).isNotNull();
        Node op = SOAPResponseValidator.getNextElement(body);
        assertThat(op.getNodeName()).isEqualTo("GetUserResponse");
        assertThat(SOAPResponseValidator.createXPathExpression("a.b", env, body, op))
                .isEqualTo("/Envelope/Body/GetUserResponse/a/b");
        assertThat(SOAPResponseValidator.getNodeByNameCaseInsensitive(env, "nope")).isNull();
    }

    @Test
    void soapRequestParametersAreFilledIntoTheEnvelope() throws Exception {
        String req = "<Envelope><Body><GetUser><id>0</id><name>?</name></GetUser></Body></Envelope>";
        Document d = DocumentBuilderFactory.newInstance().newDocumentBuilder()
                .parse(new ByteArrayInputStream(req.getBytes(StandardCharsets.UTF_8)));
        TestCase t = tc();
        t.getSoapParameterValues().put("id", "42");
        t.getSoapParameterValues().put("name", "zed");
        SOAPResponseValidator.processSOAPRequest(d, t);
        assertThat(d.getElementsByTagName("id").item(0).getTextContent()).isEqualTo("42");
        assertThat(d.getElementsByTagName("name").item(0).getTextContent()).isEqualTo("zed");
        t.setSoapParameterValues(null);
        SOAPResponseValidator.processSOAPRequest(d, t);   // no-op
    }

    @Test
    void soapResponsesValidateAbsolutePathsAndCaptureMappedValues() {
        // DELTA-187 finding S1: getNodeValue builds an envelope-relative XPath and then ignores it, so only
        // absolute dotted paths resolve; the mapped value/count helpers ARE relative to the result element.
        TestCase t = tc("Envelope.Body.GetUserResponse.GetUserResult.id");
        Map<String, String> wf = t.getWorkflowContextParameterMap();
        wf.put("uid", "Envelope.Body.GetUserResponse.GetUserResult.id");
        wf.put("rows", "#responseMappedValue[row n]");
        wf.put("tot", "#responseMappedCount[total]");
        TestCaseReport rep = run(new SOAPResponseValidator(), t, SOAP, new FakeResponse());
        assertThat(rep.getStatus()).as(rep.getError()).isEqualTo("Success");
        assertThat(vars(t)).containsEntry("uid", "9");
        assertThat(ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "rows")).hasSize(2);
        assertThat(ctx.getWorkflowContextHandler().getSuiteWorkflowScenarioContextValues(t, "tot")).hasSize(2);
    }
}
