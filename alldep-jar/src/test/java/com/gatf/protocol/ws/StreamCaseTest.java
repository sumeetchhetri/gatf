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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.time.Duration;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.core.type.TypeReference;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.report.TestCaseReport;

/**
 * Δ166: API cases with a {@code stream} block: the JSON / XML case files load it, {@link StreamCaseRunner} runs it
 * against the in-process fixtures and the report carries the transcript (pass) or the failure plus transcript.
 */
class StreamCaseTest {

    static WsFixture ws;
    static SseFixture sse;
    static final HttpClient CLIENT = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    @BeforeAll
    static void start() throws Exception {
        ws = new WsFixture();
        sse = new SseFixture();
    }

    @AfterAll
    static void stop() throws Exception {
        ws.close();
        sse.close();
    }

    private static final String JSON_CASES = "[{\"name\":\"chat\",\"url\":\"chat\",\"method\":\"GET\",\"headers\":{\"Authorization\":\"Bearer s3cret\"},"
            + "\"stream\":{\"type\":\"ws\",\"protocols\":[\"chat.v1\"],\"steps\":["
            + "{\"send\":\"{\\\"type\\\":\\\"join\\\",\\\"room\\\":\\\"lobby\\\"}\"},"
            + "{\"expect\":\"{\\\"type\\\":\\\"joined\\\"}\",\"match\":\"json\",\"within\":5000},"
            + "{\"send\":\"hi $who\"},"
            + "{\"expect\":\"echo: hi alice\",\"within\":5000},"
            + "{\"close\":1000,\"reason\":\"done\"}]}}]";

    private static final String XML_CASES = "<TestCases><TestCase><name>prices</name><url>events</url><method>GET</method>"
            + "<stream><type>sse</type><events><event>price</event><event>status</event></events><steps>"
            + "<step><expect>ready</expect></step>"
            + "<step><event>price</event><match>json</match><expect>{\"symbol\":\"ACME\"}</expect><within>5000</within></step>"
            + "</steps></stream></TestCase></TestCases>";

    private static HttpRequest request(String url, String... headers) {
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).GET();
        for (int i = 0; i < headers.length; i += 2) b.header(headers[i], headers[i + 1]);
        return b.build();
    }

    @Test
    void jsonWsCaseRunsAndReportsTheTranscript() throws Exception {
        List<TestCase> cases = WorkflowContextHandler.OM.readValue(JSON_CASES, new TypeReference<List<TestCase>>() {});
        TestCase tc = cases.get(0);
        assertThat(tc.getStream().kind()).isEqualTo("ws");
        assertThat(tc.getStream().getSteps()).hasSize(5);
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(ws.httpUrl("/chat"), "Authorization", "Bearer s3cret"), tc, rep, System.currentTimeMillis(),
                s -> s.replace("$who", "alice")).get();
        assertThat(rep.getStatus()).as(rep.getErrorText()).isEqualTo("Success");
        assertThat(rep.getResponseStatusCode()).isEqualTo(101);
        assertThat(rep.getResponseContent()).contains("subprotocol chat.v1").contains("> hi alice").contains("< echo: hi alice")
                .contains("close sent 1000 done").doesNotContain("s3cret");
        assertThat(ws.lastHeaders.get("authorization")).isEqualTo("Bearer s3cret");
        assertThat(tc.isFailed()).isFalse();
    }

    @Test
    void xmlSseCaseRuns() throws Exception {
        List<TestCase> cases = WorkflowContextHandler.XOM.readValue(XML_CASES, new TypeReference<List<TestCase>>() {});
        TestCase tc = cases.get(0);
        assertThat(tc.getStream().getEvents()).containsExactly("price", "status");
        assertThat(tc.getStream().getSteps()).hasSize(2);
        assertThat(tc.getStream().getSteps().get(1).getEvent()).isEqualTo("price");
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(sse.url("/events")), tc, rep, System.currentTimeMillis(), null).get();
        assertThat(rep.getStatus()).as(rep.getErrorText()).isEqualTo("Success");
        assertThat(rep.getResponseStatusCode()).isEqualTo(200);
        assertThat(rep.getResponseContent()).contains("< [price] {\"symbol\":\"ACME\"");
    }

    @Test
    void aTimeoutFailsTheCaseWithTheTranscript() throws Exception {
        TestCase tc = WorkflowContextHandler.OM.readValue("{\"name\":\"slow\",\"url\":\"x\",\"method\":\"GET\",\"stream\":{\"type\":\"ws\",\"steps\":["
                + "{\"send\":\"silent\"},{\"expect\":\"reply\",\"within\":300}]}}", TestCase.class);
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(ws.httpUrl("/chat")), tc, rep, System.currentTimeMillis(), null).get();
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getFailureReason()).isEqualTo("Exception");
        assertThat(rep.getError()).isEqualTo("ws expect slow text reply: no matching message within 300ms");
        assertThat(rep.getErrorText()).contains("--- transcript ws slow ---").contains("> silent");
        assertThat(rep.getResponseContent()).contains("> silent").contains("expect failed");
        assertThat(tc.isFailed()).isTrue();
    }

    @Test
    void anInvalidBlockFailsBeforeConnecting() throws Exception {
        TestCase tc = WorkflowContextHandler.OM.readValue("{\"name\":\"bad\",\"url\":\"x\",\"method\":\"GET\",\"stream\":{\"type\":\"sse\",\"steps\":[{\"send\":\"x\"}]}}", TestCase.class);
        TestCaseReport rep = new TestCaseReport();
        int before = ws.disconnects.get();
        StreamCaseRunner.run(CLIENT, request(ws.httpUrl("/chat")), tc, rep, System.currentTimeMillis(), null).get();
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getError()).contains("invalid stream block").contains("SSE is receive-only");
        assertThat(ws.disconnects.get()).isEqualTo(before);
    }

    @Test
    void aStreamCaseWithALoadEngineFailsClearly() throws Exception {
        TestCase tc = WorkflowContextHandler.OM.readValue("{\"name\":\"perf\",\"url\":\"x\",\"method\":\"GET\",\"perfConfig\":{\"type\":\"vegeta\"},"
                + "\"stream\":{\"type\":\"ws\",\"steps\":[{\"send\":\"x\"}]}}", TestCase.class);
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(ws.httpUrl("/chat")), tc, rep, System.currentTimeMillis(), null).get();
        assertThat(rep.getStatus()).isEqualTo("Failed");
        assertThat(rep.getError()).contains("can't be load-tested");
    }

    @Test
    void theExecutorsAcceptEncodingIsNotForwarded() throws Exception {
        TestCase tc = WorkflowContextHandler.OM.readValue("{\"name\":\"enc\",\"url\":\"enc\",\"method\":\"GET\",\"stream\":{\"type\":\"sse\",\"steps\":["
                + "{\"expect\":\"accept-encoding=null\",\"within\":5000}]}}", TestCase.class);
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(sse.url("/enc"), "Accept-Encoding", "gzip"), tc, rep, System.currentTimeMillis(), null).get();
        assertThat(rep.getStatus()).as(rep.getErrorText()).isEqualTo("Success");
    }

    @Test
    void anUnresolvedVariableIsNotedInTheTranscript() throws Exception {
        TestCase tc = WorkflowContextHandler.OM.readValue("{\"name\":\"v\",\"url\":\"x\",\"method\":\"GET\",\"stream\":{\"type\":\"ws\",\"steps\":["
                + "{\"send\":\"hi ${nobody}\"},{\"expect\":\"echo: hi ${nobody}\",\"within\":5000}]}}", TestCase.class);
        TestCaseReport rep = new TestCaseReport();
        StreamCaseRunner.run(CLIENT, request(ws.httpUrl("/chat")), tc, rep, System.currentTimeMillis(), s -> "").get();
        assertThat(rep.getStatus()).as(rep.getErrorText()).isEqualTo("Success");
        assertThat(rep.getResponseContent()).contains("variables not resolved, value used as written: hi ${nobody}");
    }

    @Test
    void specValidation() {
        StreamSpec s = new StreamSpec();
        assertThatThrownBy(s::validate).hasMessageContaining("stream.type must be ws or sse");
        s.setType("WebSocket");
        assertThatThrownBy(s::validate).hasMessageContaining("stream.steps is empty");
        StreamStep st = new StreamStep();
        s.getSteps().add(st);
        assertThatThrownBy(s::validate).hasMessageContaining("exactly one of");
        st.setSend("x");
        st.setExpect("y");
        assertThatThrownBy(s::validate).hasMessageContaining("exactly one of");
        st.setSend(null);
        st.setMatch("regex");
        st.setExpect("(");
        assertThatThrownBy(s::validate).hasMessageContaining("invalid regex");
        st.setExpect(null);
        st.setClose(1006);
        assertThatThrownBy(s::validate).hasMessageContaining("1000 or 3000-4999");
        st.setClose(4000);
        s.setMaxMessages(0);
        assertThatThrownBy(s::validate).hasMessageContaining("maxMessages");
        s.setMaxMessages(5);
        s.validate();
    }

    @Test
    void testCaseCopyAndXmlRoundTripKeepTheBlock() throws Exception {
        List<TestCase> cases = WorkflowContextHandler.XOM.readValue(XML_CASES, new TypeReference<List<TestCase>>() {});
        TestCase copy = new TestCase(cases.get(0));
        assertThat(copy.getStream()).isSameAs(cases.get(0).getStream());
        String xml = WorkflowContextHandler.XOM.writeValueAsString(cases.get(0));
        assertThat(xml).contains("<stream>").contains("<event>price</event>").contains("<step>");
        TestCase back = WorkflowContextHandler.XOM.readValue(xml, TestCase.class);
        assertThat(back.getStream().getSteps()).hasSize(2);
        String json = WorkflowContextHandler.OM.writeValueAsString(cases.get(0));
        assertThat(WorkflowContextHandler.OM.readValue(json, TestCase.class).getStream().getEvents()).containsExactly("price", "status");
    }
}
