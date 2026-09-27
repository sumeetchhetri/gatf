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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.google.protobuf.DescriptorProtos.DescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.MethodDescriptorProto;
import com.google.protobuf.DescriptorProtos.ServiceDescriptorProto;
import com.google.protobuf.Descriptors;

/** Δ174b leak test, gRPC seam: a resolved {@code ${secret:…}} value never reaches the report's grpcurl line or response metadata. */
class GrpcSecretLeakTest {

    static final String V = "lk174b-grpc-Mz4Pq7Vs1Nk9";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    static Descriptors.MethodDescriptor method() throws Exception {
        FileDescriptorProto fdp = FileDescriptorProto.newBuilder().setName("lk.proto").setPackage("lk")
                .addMessageType(DescriptorProto.newBuilder().setName("Req"))
                .addService(ServiceDescriptorProto.newBuilder().setName("Svc")
                        .addMethod(MethodDescriptorProto.newBuilder().setName("Get").setInputType(".lk.Req").setOutputType(".lk.Req")))
                .build();
        return Descriptors.FileDescriptor.buildFrom(fdp, new Descriptors.FileDescriptor[0]).findServiceByName("Svc").findMethodByName("Get");
    }

    @Test
    void resolvedValueNeverInGrpcurlOrReportHeaders() throws Exception {
        String v = SecretFixture.resolve("LK174B_GRPC", V);
        Map<String, String> md = new LinkedHashMap<String, String>();
        md.put("x-tenant", v);              // a harmless name: TraceRedact keeps it, the global redactor must not
        md.put("authorization", "Bearer " + v);
        String cmd = GrpcCaseExecutor.grpcurl(GrpcTarget.parse("localhost:50051", null, null), null, method(),
                "{\"tenant\":\"" + v + "\"}", md, new GrpcConfig());
        assertFalse(SecretFixture.leaks(cmd, V), cmd);
        assertTrue(cmd.startsWith("grpcurl -plaintext") && cmd.endsWith("lk.Svc/Get"), cmd);

        Map<String, List<String>> res = new LinkedHashMap<String, List<String>>();
        res.put("x-echo", Arrays.asList("echo " + v, "plain"));
        Map<String, List<String>> shown = GrpcCaseExecutor.reportHeaders(res);
        assertFalse(SecretFixture.leaks(String.valueOf(shown), V), String.valueOf(shown));
        assertTrue(shown.get("x-echo").contains("plain"), String.valueOf(shown));
        assertTrue(res.get("x-echo").get(0).contains(V), "the validators still read the real metadata");
    }
}
