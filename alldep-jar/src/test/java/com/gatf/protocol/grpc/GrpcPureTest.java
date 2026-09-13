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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.google.protobuf.DescriptorProtos.FieldDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.DescriptorProtos.FileDescriptorSet;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;

import io.grpc.Metadata;

/** Δ165 R1: the pure pieces (.proto parser, schema linking and lookup, JSON mapping, target, status, config). */
class GrpcPureTest {

    @TempDir
    Path tmp;

    // ------------------------------------------------------------------ ProtoParser

    @Test
    void parsesTheFixtureAndLinksImportsAndWellKnownTypes() throws Exception {
        GrpcSchema s = GrpcFixture.shopSchema();
        assertThat(s.serviceNames()).containsExactly("fixture.v1.Shop");
        Descriptors.MethodDescriptor list = s.findMethod("fixture.v1.Shop/ListItems");
        assertThat(list.isServerStreaming()).isTrue();
        assertThat(list.isClientStreaming()).isFalse();
        Descriptors.Descriptor item = list.getOutputType();
        assertThat(item.getFullName()).isEqualTo("fixture.v1.Item");
        assertThat(item.findFieldByName("stock").isMapField()).isTrue();
        assertThat(item.findFieldByName("added").getMessageType().getFullName()).isEqualTo("google.protobuf.Timestamp");
        assertThat(item.findFieldByName("list_price").getMessageType().getFullName()).isEqualTo("fixture.common.Money");
        assertThat(item.findFieldByName("category").getEnumType().getFullName()).isEqualTo("fixture.v1.Category");
        assertThat(item.findFieldByName("dims").getMessageType().getFullName()).isEqualTo("fixture.v1.Item.Dimensions");
        assertThat(item.findFieldByName("discount").getJsonName()).isEqualTo("discountPct");
        assertThat(item.findFieldByName("discount").getContainingOneof().getName()).isEqualTo("promo");
        Descriptors.FieldDescriptor rating = item.findFieldByName("rating");
        assertThat(rating.toProto().getProto3Optional()).isTrue();
        assertThat(rating.getContainingOneof().getName()).isEqualTo("_rating");
        assertThat(rating.hasPresence()).isTrue();
        // the synthetic oneof comes after the real one
        assertThat(item.getOneofs().get(0).getName()).isEqualTo("promo");
        assertThat(s.findMethod("fixture.v1.Shop/Upload").isClientStreaming()).isTrue();
    }

    @Test
    void parserHandlesProto2CommentsOptionsAndEscapes() {
        String src = "/* block\n comment */ syntax = 'proto2';\n"
                + "package a.b; option (my.opt) = { x: 1 nested { y: \"}\" } };\n"
                + "message M {\n"
                + "  required string s = 1 [default = \"q\\\"\\x41\\101\"];\n"
                + "  optional int32 n = 2 [default = -3, (custom).thing = true];\n"
                + "  optional E e = 3 [default = TWO];\n"
                + "  repeated int64 r = 4 [packed = true];\n"
                + "  extensions 100 to max; reserved 9, 10 to 12; reserved \"old\";\n"
                + "  enum E { option allow_alias = true; ONE = 1; UNO = 1; TWO = 0x2; NEG = -1 [deprecated = true]; }\n"
                + "  optional .a.b.M.E fq = 5;\n"
                + "}\n"
                + "extend M { optional int32 ext = 100; }\n"
                + "service S { option (x) = 1; rpc Call (M) returns (stream M); rpc Up(stream M) returns (M) {} }\n";
        FileDescriptorProto f = ProtoParser.parse("a/b/m.proto", src);
        assertThat(f.getSyntax()).isEmpty();                                   // proto2: syntax left unset, like protoc
        FieldDescriptorProto s = f.getMessageType(0).getField(0);
        assertThat(s.getLabel()).isEqualTo(FieldDescriptorProto.Label.LABEL_REQUIRED);
        assertThat(s.getDefaultValue()).isEqualTo("q\"AA");
        assertThat(f.getMessageType(0).getField(1).getDefaultValue()).isEqualTo("-3");
        assertThat(f.getMessageType(0).getField(3).getOptions().getPacked()).isTrue();
        assertThat(f.getMessageType(0).getEnumType(0).getValueList()).extracting(v -> v.getNumber()).containsExactly(1, 1, 2, -1);
        assertThat(f.getService(0).getMethod(0).getServerStreaming()).isTrue();
        assertThat(f.getService(0).getMethod(1).getClientStreaming()).isTrue();
        GrpcSchema schema = GrpcSchema.link(Collections.singletonList(f), null);
        Descriptors.Descriptor m = schema.findMethod("a.b.S/Call").getInputType();
        assertThat(m.findFieldByName("e").getDefaultValue().toString()).isEqualTo("TWO");
        assertThat(m.findFieldByName("fq").getEnumType().getFullName()).isEqualTo("a.b.M.E");
    }

    @Test
    void parserNamesMapEntriesLikeProtoc() {
        assertThat(ProtoParser.camel("stock")).isEqualTo("Stock");
        assertThat(ProtoParser.camel("per_region_stock")).isEqualTo("PerRegionStock");
        assertThat(ProtoParser.camel("a_1b")).isEqualTo("A1b");
        FileDescriptorProto f = ProtoParser.parse("x.proto", "syntax=\"proto3\"; message M { map<string, M> by_id = 1; }");
        assertThat(f.getMessageType(0).getNestedType(0).getName()).isEqualTo("ByIdEntry");
        assertThat(f.getMessageType(0).getNestedType(0).getOptions().getMapEntry()).isTrue();
    }

    @Test
    void parserRejectsWhatItCannotRepresentWithALine() {
        assertThatThrownBy(() -> ProtoParser.parse("g.proto", "syntax='proto2';\nmessage M {\n optional group G = 1 { } }"))
                .hasMessageContaining("g.proto:3").hasMessageContaining("groups");
        assertThatThrownBy(() -> ProtoParser.parse("e.proto", "edition = \"2023\";")).hasMessageContaining("editions");
        assertThatThrownBy(() -> ProtoParser.parse("b.proto", "syntax='proto3';\nmessage M {\n  string s = ;\n}"))
                .hasMessageContaining("b.proto:3");
        assertThatThrownBy(() -> ProtoParser.parse("u.proto", "message M { string s = 1;")).hasMessageContaining("not closed");
        assertThatThrownBy(() -> ProtoParser.parse("s.proto", "syntax = \"proto4\";")).hasMessageContaining("unsupported syntax");
        assertThatThrownBy(() -> ProtoParser.parse("c.proto", "/* never closed")).hasMessageContaining("unterminated comment");
    }

    @Test
    void fieldNamedLikeAKeywordIsStillAField() {
        FileDescriptorProto f = ProtoParser.parse("k.proto", "syntax='proto3'; message map { int32 x = 1; } message M { map message = 1; string service = 2; repeated map option = 3; }");
        GrpcSchema s = GrpcSchema.link(Collections.singletonList(f), null);
        Descriptors.Descriptor m = s.files().iterator().next().findMessageTypeByName("M");
        assertThat(m.findFieldByName("message").getMessageType().getName()).isEqualTo("map");
        assertThat(m.findFieldByName("service").getType()).isEqualTo(Descriptors.FieldDescriptor.Type.STRING);
        assertThat(m.findFieldByName("option").isRepeated()).isTrue();
    }

    @Test
    void syntheticOneofNamesFollowProtoc() {
        // verifier round 1: names must not clash with later fields/oneofs, and a leading "_" is not doubled
        FileDescriptorProto f = ProtoParser.parse("o.proto", "syntax='proto3'; message M { optional int32 foo = 1; int32 _foo = 2;"
                + " optional int32 _x = 3; optional int32 bar = 4; oneof _bar { string q = 5; } }");
        List<String> oneofs = new java.util.ArrayList<>();
        f.getMessageType(0).getOneofDeclList().forEach(o -> oneofs.add(o.getName()));
        assertThat(oneofs).containsExactly("_bar", "X_foo", "X_x", "X_bar");
        GrpcSchema s = GrpcSchema.link(Collections.singletonList(f), null);
        Descriptors.Descriptor m = s.files().iterator().next().findMessageTypeByName("M");
        assertThat(m.findFieldByName("foo").getContainingOneof().getName()).isEqualTo("X_foo");
        assertThat(m.findFieldByName("bar").getContainingOneof().getName()).isEqualTo("X_bar");
        assertThat(m.findFieldByName("q").getContainingOneof().getName()).isEqualTo("_bar");
    }

    @Test
    void escapesAndBytesDefaultsMatchProtoc() {
        FileDescriptorProto f = ProtoParser.parse("d.proto", "syntax='proto2'; message M {"
                + " optional string u = 1 [default = \"\\u00e9\\U0001F600\\a\\v\"];"
                + " optional bytes b = 2 [default = \"\\\\x\\001\\377\"]; }");
        assertThat(f.getMessageType(0).getField(0).getDefaultValue()).isEqualTo("\u00e9\uD83D\uDE00\u0007\u000B");
        assertThat(f.getMessageType(0).getField(1).getDefaultValue()).isEqualTo("\\\\x\\001\\377");
        GrpcSchema s = GrpcSchema.link(Collections.singletonList(f), null);
        Descriptors.Descriptor m = s.files().iterator().next().findMessageTypeByName("M");
        assertThat(((com.google.protobuf.ByteString) m.findFieldByName("b").getDefaultValue()).toByteArray())
                .containsExactly('\\', 'x', 1, (byte) 0xff);
        assertThatThrownBy(() -> ProtoParser.parse("e.proto", "message M { optional string s = 1 [default = \"\\u12\"]; }"))
                .hasMessageContaining("bad \\u escape");
    }

    @Test
    void parserRejectsWhatProtocRejectsAndKeepsStreamAsAName() {
        assertThatThrownBy(() -> ProtoParser.parse("n.proto", "syntax='proto3'; message M { int32 a = 4294967297; }"))
                .hasMessageContaining("field number out of range");
        assertThatThrownBy(() -> ProtoParser.parse("n.proto", "syntax='proto3'; message M { int32 a = 0; }"))
                .hasMessageContaining("field number out of range");
        assertThatThrownBy(() -> ProtoParser.parse("k.proto", "syntax='proto3'; message M { map<float, int32> m = 1; }"))
                .hasMessageContaining("invalid map key type float");
        assertThatThrownBy(() -> ProtoParser.parse("k.proto", "syntax='proto3'; message K {} message M { map<K, int32> m = 1; }"))
                .hasMessageContaining("invalid map key type K");
        FileDescriptorProto f = ProtoParser.parse("s.proto", "syntax='proto3'; package stream; message R {}"
                + " service S { rpc A(stream.R) returns (stream stream.R); rpc B(stream R) returns (R); }");
        assertThat(f.getService(0).getMethod(0).getClientStreaming()).isFalse();
        assertThat(f.getService(0).getMethod(0).getInputType()).isEqualTo("stream.R");
        assertThat(f.getService(0).getMethod(0).getServerStreaming()).isTrue();
        assertThat(f.getService(0).getMethod(1).getClientStreaming()).isTrue();
        assertThat(GrpcSchema.link(Collections.singletonList(f), null).findMethod("stream.S/A").getInputType().getFullName()).isEqualTo("stream.R");
    }

    @Test
    void evictedChannelIsShutDownOnlyAfterItsLastCall() throws Exception {
        GrpcChannels.shutdownAll();
        try {
            GrpcChannels.Lease first = GrpcChannels.acquire(GrpcTarget.parse("localhost:1", null, null), null, null);
            for (int p = 2; p <= GrpcChannels.MAX + 1; p++) {
                GrpcChannels.acquire(GrpcTarget.parse("localhost:" + p, null, null), null, null).close();
            }
            assertThat(GrpcChannels.size()).isEqualTo(GrpcChannels.MAX);
            assertThat(first.channel().isShutdown()).isFalse();         // evicted while in use: still usable
            first.close();
            assertThat(first.channel().isShutdown()).isTrue();          // last user gone: shut down
            first.close();                                              // harmless twice
            GrpcChannels.Lease again = GrpcChannels.acquire(GrpcTarget.parse("localhost:1", null, null), null, null);
            assertThat(again.channel()).isNotSameAs(first.channel());
            again.close();
        } finally {
            GrpcChannels.shutdownAll();
        }
    }

    // ------------------------------------------------------------------ GrpcSchema

    @Test
    void importsResolveOnlyThroughImportRoots() throws Exception {
        // without the root that makes "fixture/v1/common.proto" resolvable the import fails clearly
        assertThatThrownBy(() -> GrpcSchema.fromProtoFiles(Collections.singletonList(GrpcFixture.SHOP_PROTO.toFile()), Collections.emptyList()))
                .hasMessageContaining("import not found: fixture/v1/common.proto");
        // an import cannot climb out of its roots
        Path root = Files.createDirectories(tmp.resolve("root"));
        Files.write(tmp.resolve("secret.proto"), "syntax='proto3'; message S {}".getBytes(StandardCharsets.UTF_8));
        Files.write(root.resolve("a.proto"), "syntax='proto3'; import \"../secret.proto\"; message A { S s = 1; }".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> GrpcSchema.fromProtoFiles(Collections.singletonList(root.resolve("a.proto").toFile()), Collections.emptyList()))
                .hasMessageContaining("import not found: ../secret.proto");
    }

    @Test
    void importCycleIsReported() {
        FileDescriptorProto a = ProtoParser.parse("a.proto", "syntax='proto3'; import \"b.proto\"; message A {}");
        FileDescriptorProto b = ProtoParser.parse("b.proto", "syntax='proto3'; import \"a.proto\"; message B {}");
        assertThatThrownBy(() -> GrpcSchema.link(Arrays.asList(a, b), null)).hasMessageContaining("import cycle");
    }

    @Test
    void descriptorSetAloneIsEnough() throws Exception {
        GrpcSchema src = GrpcFixture.shopSchema();
        FileDescriptorSet.Builder set = FileDescriptorSet.newBuilder();
        for (Descriptors.FileDescriptor f : src.files()) set.addFile(f.toProto());
        GrpcSchema s = GrpcSchema.fromDescriptorSet(new ByteArrayInputStream(set.build().toByteArray()));
        assertThat(s.findMethod("/fixture.v1.Shop/GetItem").getInputType().getName()).isEqualTo("GetItemRequest");
    }

    @Test
    void methodLookupForms() throws Exception {
        GrpcSchema s = GrpcFixture.shopSchema();
        assertThat(s.findMethod("fixture.v1.Shop.Echo").getName()).isEqualTo("Echo");
        assertThat(s.findMethod("Shop/Echo").getService().getFullName()).isEqualTo("fixture.v1.Shop");
        assertThatThrownBy(() -> s.findMethod("fixture.v1.Shop/Nope")).hasMessageContaining("it has [GetItem, ListItems");
        assertThatThrownBy(() -> s.findMethod("other.Svc/X")).hasMessageContaining("known services: [fixture.v1.Shop]");
        assertThatThrownBy(() -> s.findMethod("Echo")).hasMessageContaining("package.Service/Method");
        FileDescriptorProto a = ProtoParser.parse("a.proto", "syntax='proto3'; package p1; message E {} service Svc { rpc M(E) returns (E); }");
        FileDescriptorProto b = ProtoParser.parse("b.proto", "syntax='proto3'; package p2; message E {} service Svc { rpc M(E) returns (E); }");
        GrpcSchema two = GrpcSchema.link(Arrays.asList(a, b), null);
        assertThatThrownBy(() -> two.findMethod("Svc/M")).hasMessageContaining("ambiguous");
        assertThat(two.findMethod("p2.Svc/M").getService().getFullName()).isEqualTo("p2.Svc");
    }

    // ------------------------------------------------------------------ GrpcJson

    @Test
    void jsonRoundTripUsesCanonicalMappingAndDefaults() throws Exception {
        GrpcSchema s = GrpcFixture.shopSchema();
        Descriptors.Descriptor item = s.findMethod("fixture.v1.Shop/GetItem").getOutputType();
        GrpcJson json = new GrpcJson(s.typeRegistry(), false, false, false);
        DynamicMessage m = json.toMessage(item, "{\"id\":\"x\",\"priceCents\":\"42\",\"category\":\"TOYS\",\"stock\":{\"a\":1},"
                + "\"added\":\"2024-01-02T03:04:05Z\",\"discountPct\":1.5,\"blob\":\"AQI=\",\"listPrice\":{\"currency\":\"INR\",\"units\":\"9\"}}");
        String out = json.toJson(m);
        assertThat(out).contains("\"priceCents\": \"42\"", "\"category\": \"TOYS\"", "\"added\": \"2024-01-02T03:04:05Z\"",
                "\"discountPct\": 1.5", "\"blob\": \"AQI=\"", "\"name\": \"\"", "\"tags\": []");
        assertThat(out).doesNotContain("\"rating\"");                       // proto3 optional, unset: has presence, not printed
        assertThat(new GrpcJson(s.typeRegistry(), false, true, true).toJson(m)).contains("\"price_cents\"").doesNotContain("\"name\"");
        assertThat(json.toMessage(item, "  ")).isEqualTo(DynamicMessage.getDefaultInstance(item));
        assertThatThrownBy(() -> json.toMessage(item, "{\"nope\":1}")).hasMessageContaining("fixture.v1.Item").hasMessageContaining("nope");
        assertThat(new GrpcJson(s.typeRegistry(), true, false, false).toMessage(item, "{\"nope\":1,\"id\":\"k\"}").toString()).contains("k");
        assertThat(json.toJsonArray(Collections.emptyList())).isEqualTo("[]");
    }

    // ------------------------------------------------------------------ GrpcTarget, status, config, metadata

    @Test
    void targetParsing() {
        GrpcTarget t = GrpcTarget.parse("grpcs://api.example.com", null, null);
        assertThat(t.host).isEqualTo("api.example.com"); assertThat(t.port).isEqualTo(443); assertThat(t.tls).isTrue();
        t = GrpcTarget.parse("grpc://localhost:50051", null, null);
        assertThat(t.tls).isFalse(); assertThat(t.authority()).isEqualTo("localhost:50051");
        t = GrpcTarget.parse("localhost:50051", null, true);
        assertThat(t.tls).isTrue();
        t = GrpcTarget.parse("svc:443", null, null);
        assertThat(t.tls).isTrue();
        t = GrpcTarget.parse(null, "https://user:pw@api.example.com:8443/base/path", null);
        assertThat(t.host).isEqualTo("api.example.com"); assertThat(t.port).isEqualTo(8443); assertThat(t.tls).isTrue();
        t = GrpcTarget.parse("  ", "http://localhost", null);
        assertThat(t.port).isEqualTo(80); assertThat(t.tls).isFalse();
        t = GrpcTarget.parse("[::1]:9000", null, null);
        assertThat(t.host).isEqualTo("::1"); assertThat(t.authority()).isEqualTo("[::1]:9000");
        assertThatThrownBy(() -> GrpcTarget.parse("localhost", null, null)).hasMessageContaining("no port");
        assertThatThrownBy(() -> GrpcTarget.parse("ftp://h:1", null, null)).hasMessageContaining("unsupported gRPC target scheme");
        assertThatThrownBy(() -> GrpcTarget.parse("h:99999", null, null)).hasMessageContaining("bad port");
        assertThatThrownBy(() -> GrpcTarget.parse(null, null, null)).hasMessageContaining("no gRPC target");
    }

    @Test
    void statusNames() {
        assertThat(GrpcStatusNames.code("not_found")).isEqualTo(5);
        assertThat(GrpcStatusNames.code("5")).isEqualTo(5);
        assertThat(GrpcStatusNames.code(null)).isEqualTo(0);
        assertThat(GrpcStatusNames.code("17")).isEqualTo(-1);
        assertThat(GrpcStatusNames.code("NOPE")).isEqualTo(-1);
        assertThat(GrpcStatusNames.name(16)).isEqualTo("UNAUTHENTICATED");
        assertThat(GrpcStatusNames.name(42)).isEqualTo("CODE_42");
        for (io.grpc.Status.Code c : io.grpc.Status.Code.values()) assertThat(GrpcStatusNames.name(c.value())).isEqualTo(c.name());
    }

    @Test
    void configProblemsAndReflectionDefault() {
        GrpcConfig c = new GrpcConfig();
        assertThat(c.problems()).anyMatch(p -> p.contains("grpc.method is required"));
        c.setMethod("a.S/M");
        assertThat(c.problems()).isEmpty();
        assertThat(c.useReflection()).isTrue();
        c.setProtoFiles(Collections.singletonList("x.proto"));
        assertThat(c.useReflection()).isFalse();
        c.setReflection(true);
        assertThat(c.useReflection()).isTrue();
        GrpcConfig d = new GrpcConfig();
        d.setMethod("a.S/M"); d.setReflection(false); d.setClientCert("c.pem"); d.setExpectedStatus("TEAPOT"); d.setDeadlineMs(-1);
        assertThat(d.problems()).hasSize(4);
        GrpcConfig copy = c.copy();
        copy.getProtoFiles().add("y.proto");
        assertThat(c.getProtoFiles()).containsExactly("x.proto");
    }

    @Test
    void headersBecomeMetadataAndReservedOnesAreDropped() {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("X-Tenant", "acme");
        h.put("Content-Type", "application/json");
        h.put("grpc-timeout", "1S");
        h.put("trace-bin", "AQID");
        Metadata md = GrpcInvoker.metadata(h);
        assertThat(md.get(Metadata.Key.of("x-tenant", Metadata.ASCII_STRING_MARSHALLER))).isEqualTo("acme");
        assertThat(md.get(Metadata.Key.of("trace-bin", Metadata.BINARY_BYTE_MARSHALLER))).containsExactly(1, 2, 3);
        assertThat(md.keys()).containsExactlyInAnyOrder("x-tenant", "trace-bin");
        Map<String, List<String>> back = GrpcInvoker.toMap(md);
        assertThat(back.get("trace-bin")).containsExactly("AQID");
        Map<String, String> bad = Collections.singletonMap("bad header", "v");
        assertThatThrownBy(() -> GrpcInvoker.metadata(bad)).hasMessageContaining("bad header");
    }

    @Test
    void errorBodyIsValidJson() throws Exception {
        assertThat(GrpcCaseExecutor.jsonString("a\"b\\c\n\u0001")).isEqualTo("\"a\\\"b\\\\c\\n\\u0001\"");
    }
}
