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
package com.gatf.protocol.grpc;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.FileOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.executor.TestCaseExecutorUtil;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;
import com.gatf.selenium.Command;
import com.google.protobuf.DescriptorProtos.FileDescriptorSet;
import com.google.protobuf.Descriptors;

/**
 * Δ165 R2: gRPC cases through {@code TestCaseExecutorUtil.executeTestCase} against a real in-process gRPC server:
 * unary, server stream, NOT_FOUND as an expected status, reflection (v1 and v1alpha), descriptor set alone, .proto files
 * alone, TLS, metadata, deadlines, stream caps, and the redacted grpcurl line.
 */
class GrpcEndToEndTest {

    @TempDir
    static Path tmp;

    static GrpcFixture plain, alpha, noReflection, tls;
    static AcceptanceTestContext context;
    static TestCaseExecutorUtil util;

    @BeforeAll
    static void start() throws Exception {
        plain = new GrpcFixture(GrpcFixture.Reflection.V1, false);
        alpha = new GrpcFixture(GrpcFixture.Reflection.V1ALPHA, false);
        noReflection = new GrpcFixture(GrpcFixture.Reflection.NONE, false);
        tls = new GrpcFixture(GrpcFixture.Reflection.V1, true);
        Files.createDirectories(tmp.resolve("tests"));
        Files.copy(Paths.get("src/test/resources/codegen-corpus/gatf-config.xml"), tmp.resolve("gatf-config.xml"), StandardCopyOption.REPLACE_EXISTING);
        GatfExecutorConfig config = Command.getConfig(tmp.resolve("gatf-config.xml").toString(), tmp.toString());
        config.setTestCasesBasePath(tmp.toString());
        config.setOutFilesBasePath(tmp.toString());
        context = new AcceptanceTestContext();
        context.setGatfExecutorConfig(config);
        context.validateAndInit(true, false);
        context.getWorkflowContextHandler().initializeSuiteContext(1);
        util = new TestCaseExecutorUtil(context);
        // schema files the cases point at, copied next to the cases like a user's project
        Path protos = Files.createDirectories(tmp.resolve("tests/protos/fixture/v1"));
        Files.copy(GrpcFixture.SHOP_PROTO, protos.resolve("shop.proto"));
        Files.copy(GrpcFixture.PROTO_ROOT.resolve("fixture/v1/common.proto"), protos.resolve("common.proto"));
        FileDescriptorSet.Builder set = FileDescriptorSet.newBuilder();
        for (Descriptors.FileDescriptor f : GrpcFixture.shopSchema().files()) set.addFile(f.toProto());
        try (FileOutputStream out = new FileOutputStream(tmp.resolve("tests/shop.protoset").toFile())) { set.build().writeTo(out); }
        Files.write(tmp.resolve("tests/ca.pem"), Files.readAllBytes(tls.certPem.toPath()));
    }

    @AfterAll
    static void stop() throws Exception {
        for (GrpcFixture f : new GrpcFixture[] { plain, alpha, noReflection, tls }) if (f != null) f.close();
        GrpcChannels.shutdownAll();
    }

    static TestCase grpcCase(String name, GrpcFixture server, String method, String body) {
        TestCase tc = new TestCase();
        tc.setName(name);
        tc.setSourcefileName("cases.xml");
        tc.setSimulationNumber(0);                               // as TestCaseFinder sets it
        tc.setBaseUrl("http://localhost:" + server.port);
        GrpcConfig g = new GrpcConfig();
        g.setMethod(method);
        g.setDeadlineMs(10_000);
        tc.setGrpc(g);
        tc.setContent(body);
        tc.setExpectedNodes(new ArrayList<>());
        return tc;
    }

    static TestCaseReport run(TestCase tc) throws Exception {
        tc.validate(context.getHttpHeaders(), null);
        context.getWorkflowContextHandler().handleContextVariables(tc, new HashMap<String, String>(), context);
        TestCaseReport r = new TestCaseReport();
        try {
            return util.executeTestCase(tc, r).get(30, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            return r;                                            // setup errors fail the case exactly like the HTTP path
        }
    }

    static JsonNode json(TestCaseReport r) throws Exception {
        return new ObjectMapper().readTree(r.getResponseContent());
    }

    // ------------------------------------------------------------------ accept: unary, stream, NOT_FOUND

    @Test
    void unaryCasePassesWithJsonAssertions() throws Exception {
        TestCase tc = grpcCase("get", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        tc.setExpectedNodes(Arrays.asList("$.name", "$.stock.blr", "$.added", "#responseHeader[grpc-status-name],==,OK"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        JsonNode body = json(r);
        assertThat(body.get("name").asText()).isEqualTo("Item sku-1");
        assertThat(body.get("category").asText()).isEqualTo("BOOKS");
        assertThat(body.get("priceCents").asText()).isEqualTo("1999");          // int64 is a JSON string
        assertThat(body.get("stock").get("blr").asInt()).isEqualTo(7);
        assertThat(body.get("added").asText()).isEqualTo("2023-11-14T22:13:20Z");
        assertThat(body.get("discountPct").asDouble()).isEqualTo(12.5);
        assertThat(body.get("blob").asText()).isEmpty();                       // defaults are printed
        assertThat(body.has("rating")).isFalse();                              // proto3 optional, unset
        assertThat(r.getResponseStatusCode()).isEqualTo(0);
        assertThat(r.getResHeaders().get("grpc-status-name")).containsExactly("OK");
        assertThat(r.getResHeaders().get("content-type")).containsExactly("application/grpc");
        assertThat(r.getCurlCmd()).isEqualTo("grpcurl -plaintext -d '{\"id\":\"sku-1\"}' localhost:" + plain.port + " fixture.v1.Shop/GetItem");
    }

    @Test
    void serverStreamCasePasses() throws Exception {
        TestCase tc = grpcCase("list", plain, "fixture.v1.Shop/ListItems", "{\"count\":3}");
        tc.setExpectedNodes(Arrays.asList("$[2].id", "#responseHeader[grpc-status],==,0"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).size()).isEqualTo(3);
        assertThat(json(r).get(2).get("id").asText()).isEqualTo("sku-3");
    }

    @Test
    void notFoundIsAssertableAsTheExpectedStatus() throws Exception {
        TestCase tc = grpcCase("missing", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"nope\"}");
        tc.getGrpc().setExpectedStatus("NOT_FOUND");
        tc.setExpectedNodes(Arrays.asList("$.grpcMessage", "#responseHeader[grpc-status-name],==,NOT_FOUND",
                "#responseHeader[grpc-message],==,no item nope"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(r.getResponseStatusCode()).isEqualTo(5);
        assertThat(json(r).get("grpcStatus").asText()).isEqualTo("NOT_FOUND");
    }

    @Test
    void anUnexpectedStatusFailsTheCase() throws Exception {
        TestCase tc = grpcCase("missing-unexpected", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"nope\"}");
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
        assertThat(r.getFailureReason()).isEqualTo(TestFailureReason.InvalidStatusCode.status);
        assertThat(r.getError()).startsWith("Expected gRPC status OK but got NOT_FOUND (no item nope)");

        TestCase ok = grpcCase("found-but-expected-missing", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        ok.getGrpc().setExpectedStatus("5");
        assertThat(run(ok).getError()).startsWith("Expected gRPC status NOT_FOUND but got OK");
    }

    @Test
    void aFailingNodeAssertionFailsTheCase() throws Exception {
        TestCase tc = grpcCase("wrong-name", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        tc.setExpectedNodes(Collections.singletonList("$.noSuchField"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
        assertThat(r.getFailureReason()).isEqualTo(TestFailureReason.NodeValidationFailed.status);
        TestCase hdr = grpcCase("wrong-status-node", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        hdr.setExpectedNodes(Collections.singletonList("#responseHeader[grpc-status-name],==,NOT_FOUND"));
        assertThat(run(hdr).getStatus()).isEqualTo(TestStatus.Failed.status);
    }

    // ------------------------------------------------------------------ schema sources, each alone

    @Test
    void shortServiceNameWorksWithReflection() throws Exception {
        // verifier round 1: "Shop/GetItem" matched only on the file paths; reflection now resolves the unique full name
        TestCase tc = grpcCase("short", plain, "Shop/GetItem", "{\"id\":\"sku-1\"}");
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).get("id").asText()).isEqualTo("sku-1");
        TestCase none = grpcCase("short-unknown", plain, "Nope/X", "{}");
        assertThat(run(none).getError()).contains("service Nope not found by reflection");
    }

    @Test
    void streamEndingExactlyAtTheCapIsNotTruncated() throws Exception {
        TestCase tc = grpcCase("exact-cap", plain, "fixture.v1.Shop/ListItems", "{\"count\":3}");
        tc.getGrpc().setMaxMessages(3);
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).size()).isEqualTo(3);
        assertThat(r.getResHeaders().containsKey("gatf-grpc-truncated")).isFalse();
    }

    @Test
    void reflectionV1alphaOnlyServerWorks() throws Exception {
        TestCase tc = grpcCase("alpha", alpha, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        tc.setExpectedNodes(Collections.singletonList("$.id"));
        assertThat(run(tc).getStatus()).isEqualTo(TestStatus.Success.status);
    }

    @Test
    void descriptorSetWorksWithoutReflection() throws Exception {
        TestCase tc = grpcCase("protoset", noReflection, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        tc.getGrpc().setDescriptorSet("shop.protoset");
        tc.setExpectedNodes(Collections.singletonList("$.id"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
    }

    @Test
    void protoFilesWorkWithoutReflection() throws Exception {
        TestCase tc = grpcCase("protofiles", noReflection, "fixture.v1.Shop/ListItems", "{\"count\":2}");
        tc.getGrpc().setProtoFiles(Collections.singletonList("protos/fixture/v1/shop.proto"));
        tc.getGrpc().setImportPaths(Collections.singletonList("protos"));
        tc.setExpectedNodes(Collections.singletonList("$[1].id"));
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).size()).isEqualTo(2);
    }

    @Test
    void reflectionAgainstAServerWithoutItSaysWhatToDo() throws Exception {
        TestCase tc = grpcCase("no-reflection", noReflection, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
        assertThat(r.getError()).contains("does not offer gRPC reflection").contains("grpc.descriptorSet");
    }

    @Test
    void unknownServiceByReflectionListsWhatTheServerHas() throws Exception {
        TestCase tc = grpcCase("unknown-svc", plain, "fixture.v1.Nope/X", "{}");
        TestCaseReport r = run(tc);
        assertThat(r.getError()).contains("service fixture.v1.Nope not found by reflection").contains("fixture.v1.Shop");
    }

    // ------------------------------------------------------------------ transport, metadata, limits

    @Test
    void tlsWithCaCertAndMetadataAndRedactedSecrets() throws Exception {
        TestCase tc = grpcCase("tls-echo", tls, "fixture.v1.Shop/Echo", "{\"text\":\"hi\"}");
        tc.setBaseUrl(null);
        tc.getGrpc().setTarget("grpcs://localhost:" + tls.port);
        tc.getGrpc().setCaCert("ca.pem");
        tc.setHeaders(new HashMap<>());
        tc.getHeaders().put("X-Tenant", "acme");
        tc.getHeaders().put("Authorization", "Bearer s3cr3t-token");
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).get("text").asText()).isEqualTo("hi");
        assertThat(json(r).get("tenant").asText()).isEqualTo("acme");
        assertThat(json(r).get("authorized").asBoolean()).isTrue();             // the server saw the real token
        assertThat(r.getCurlCmd()).doesNotContain("s3cr3t").contains("-H 'authorization: [redacted]'").contains("-H 'x-tenant: acme'")
                .doesNotContain("-plaintext");
    }

    @Test
    void tlsWithoutTrustFailsAndInsecureSkipVerifyWorks() throws Exception {
        TestCase tc = grpcCase("tls-untrusted", tls, "fixture.v1.Shop/Echo", "{\"text\":\"hi\"}");
        tc.getGrpc().setTarget("grpcs://localhost:" + tls.port);
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
        TestCase insecure = grpcCase("tls-insecure", tls, "fixture.v1.Shop/Echo", "{\"text\":\"hi\"}");
        insecure.getGrpc().setTarget("grpcs://localhost:" + tls.port);
        insecure.getGrpc().setInsecureSkipVerify(true);
        TestCaseReport ok = run(insecure);
        assertThat(ok.getStatus()).as(ok.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(ok.getCurlCmd()).startsWith("grpcurl -insecure");
    }

    @Test
    void deadlineIsEnforced() throws Exception {
        TestCase tc = grpcCase("slow", plain, "fixture.v1.Shop/Slow", "{\"text\":\"z\",\"delayMs\":\"3000\"}");
        tc.getGrpc().setDeadlineMs(300);
        long t0 = System.currentTimeMillis();
        TestCaseReport r = run(tc);
        assertThat(System.currentTimeMillis() - t0).isLessThan(2500);
        assertThat(r.getError()).contains("DEADLINE_EXCEEDED");
        TestCase expected = grpcCase("slow-expected", plain, "fixture.v1.Shop/Slow", "{\"delayMs\":\"3000\"}");
        expected.getGrpc().setDeadlineMs(300);
        expected.getGrpc().setExpectedStatus("DEADLINE_EXCEEDED");
        assertThat(run(expected).getStatus()).isEqualTo(TestStatus.Success.status);
    }

    @Test
    void endlessStreamIsCappedByMaxMessages() throws Exception {
        TestCase tc = grpcCase("ticks", plain, "fixture.v1.Shop/Ticks", "{}");
        tc.getGrpc().setMaxMessages(5);
        TestCaseReport r = run(tc);
        assertThat(r.getStatus()).as(r.getError()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).size()).isEqualTo(5);
        assertThat(json(r).get(4).get("id").asText()).isEqualTo("tick-5");
        assertThat(r.getResHeaders().get("gatf-grpc-truncated")).containsExactly("true");
    }

    @Test
    void clientStreamingAndBadJsonFailClearly() throws Exception {
        TestCase up = grpcCase("upload", plain, "fixture.v1.Shop/Upload", "{}");
        assertThat(run(up).getError()).contains("client streaming");
        TestCase bad = grpcCase("bad-json", plain, "fixture.v1.Shop/GetItem", "{\"idd\":\"x\"}");
        TestCaseReport r = run(bad);
        assertThat(r.getStatus()).isEqualTo(TestStatus.Failed.status);
        assertThat(r.getError()).contains("fixture.v1.GetItemRequest").contains("idd");
    }

    @Test
    void workflowVariablesTemplateTheBodyAndCaptureFromTheResponse() throws Exception {
        TestCase first = grpcCase("capture", plain, "fixture.v1.Shop/GetItem", "{\"id\":\"sku-1\"}");
        first.setWorkflowContextParameterMap(new HashMap<>());
        first.getWorkflowContextParameterMap().put("itemName", "$.name");
        assertThat(run(first).getStatus()).isEqualTo(TestStatus.Success.status);
        TestCase second = grpcCase("use", plain, "fixture.v1.Shop/Echo", "{\"text\":\"${itemName}\"}");
        TestCaseReport r = run(second);
        assertThat(r.getStatus()).as(r.getError() + " / " + r.getResponseContent()).isEqualTo(TestStatus.Success.status);
        assertThat(json(r).get("text").asText()).isEqualTo("Item sku-1");
    }

    // ------------------------------------------------------------------ case files

    @Test
    void xmlAndJsonCaseFilesBindTheGrpcBlock() throws Exception {
        String xml = "<TestCases><TestCase><name>x</name><grpc><target>grpc://localhost:1</target><method>fixture.v1.Shop/GetItem</method>"
                + "<protoFiles><protoFiles>a.proto</protoFiles></protoFiles><expectedStatus>NOT_FOUND</expectedStatus><deadlineMs>500</deadlineMs></grpc>"
                + "<content>{\"id\":\"1\"}</content></TestCase></TestCases>";
        List<TestCase> fromXml = WorkflowContextHandler.XOM.readValue(xml,
                new com.fasterxml.jackson.core.type.TypeReference<List<TestCase>>() {});
        assertThat(fromXml.get(0).getGrpc().getMethod()).isEqualTo("fixture.v1.Shop/GetItem");
        assertThat(fromXml.get(0).getGrpc().getProtoFiles()).containsExactly("a.proto");
        assertThat(fromXml.get(0).getGrpc().getDeadlineMs()).isEqualTo(500);
        String json = "[{\"name\":\"y\",\"grpc\":{\"method\":\"a.S/M\",\"tls\":true,\"maxMessages\":3}}]";
        List<TestCase> fromJson = WorkflowContextHandler.OM.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<List<TestCase>>() {});
        assertThat(fromJson.get(0).getGrpc().getTls()).isTrue();
        assertThat(new TestCase(fromJson.get(0)).getGrpc().getMaxMessages()).isEqualTo(3);
        // written back out (UI save path) and read again
        String out = WorkflowContextHandler.XOM.writeValueAsString(fromXml.get(0));
        assertThat(out).contains("<grpc>").contains("<method>").contains("fixture.v1.Shop/GetItem");
        TestCase again = WorkflowContextHandler.XOM.readValue(out, TestCase.class);
        assertThat(again.getGrpc().getExpectedStatus()).isEqualTo("NOT_FOUND");
    }

    @Test
    void validationSkipsHttpChecksButChecksTheBlock() {
        TestCase tc = new TestCase();
        tc.setName("v");
        tc.setGrpc(new GrpcConfig());
        tc.getGrpc().setMethod("a.S/M");
        tc.setContent("{}");                                     // no Content-Type header needed
        tc.validate(context.getHttpHeaders(), "http://localhost:1");
        tc.getGrpc().setMethod(null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> tc.validate(context.getHttpHeaders(), "http://localhost:1"))
                .hasMessageContaining("grpc.method is required");
        TestCase noTarget = new TestCase();
        noTarget.setName("n");
        noTarget.setGrpc(new GrpcConfig());
        noTarget.getGrpc().setMethod("a.S/M");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> noTarget.validate(context.getHttpHeaders(), null))
                .hasMessageContaining("No grpc.target or Base URL");
    }
}
