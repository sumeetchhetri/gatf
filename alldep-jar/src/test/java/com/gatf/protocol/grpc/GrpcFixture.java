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

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.Key;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.util.Base64;
import java.util.Collections;
import java.util.concurrent.TimeUnit;

import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.Timestamp;

import io.grpc.Context;
import io.grpc.Contexts;
import io.grpc.Metadata;
import io.grpc.Server;
import io.grpc.ServerCall;
import io.grpc.ServerCallHandler;
import io.grpc.ServerInterceptor;
import io.grpc.ServerInterceptors;
import io.grpc.ServerServiceDefinition;
import io.grpc.Status;
import io.grpc.netty.shaded.io.grpc.netty.NettyServerBuilder;
import io.grpc.protobuf.ProtoServiceDescriptorSupplier;
import io.grpc.protobuf.services.ProtoReflectionService;
import io.grpc.protobuf.services.ProtoReflectionServiceV1;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.ServerCalls;
import io.grpc.stub.StreamObserver;

/**
 * Δ165 test fixture: a real gRPC server on localhost (Netty, an ephemeral port) serving {@code fixture.v1.Shop} from
 * {@code grpc/fixture/v1/shop.proto}, built dynamically (no protoc, no generated code). Reflection v1, v1alpha or none;
 * plaintext or TLS with a throwaway self-signed certificate.
 */
final class GrpcFixture implements AutoCloseable {

    enum Reflection { V1, V1ALPHA, NONE }

    static final Path PROTO_ROOT = Paths.get("src/test/resources/grpc");
    static final Path SHOP_PROTO = PROTO_ROOT.resolve("fixture/v1/shop.proto");

    static final Context.Key<Metadata> HEADERS = Context.key("headers");

    final Server server;
    final GrpcSchema schema;
    final File certPem;
    final int port;
    volatile Metadata lastHeaders;

    static GrpcSchema shopSchema() throws Exception {
        return GrpcSchema.fromProtoFiles(Collections.singletonList(SHOP_PROTO.toFile()), Collections.singletonList(PROTO_ROOT.toFile()));
    }

    GrpcFixture(Reflection reflection, boolean tls) throws Exception {
        schema = shopSchema();
        Descriptors.ServiceDescriptor svc = schema.findMethod("fixture.v1.Shop/GetItem").getService();
        NettyServerBuilder b = NettyServerBuilder.forAddress(new java.net.InetSocketAddress("localhost", 0));
        if (tls) {
            File[] pair = selfSigned();
            certPem = pair[0];
            b.useTransportSecurity(pair[0], pair[1]);
        } else {
            certPem = null;
        }
        b.addService(ServerInterceptors.intercept(service(svc), new ServerInterceptor() {
            @Override public <Q, R> ServerCall.Listener<Q> interceptCall(ServerCall<Q, R> call, Metadata headers, ServerCallHandler<Q, R> next) {
                lastHeaders = headers;
                return Contexts.interceptCall(Context.current().withValue(HEADERS, headers), call, headers, next);
            }
        }));
        if (reflection == Reflection.V1) b.addService(ProtoReflectionServiceV1.newInstance());
        if (reflection == Reflection.V1ALPHA) b.addService(deprecatedV1alpha());
        server = b.build().start();
        port = server.getPort();
    }

    @SuppressWarnings("deprecation")
    private static io.grpc.BindableService deprecatedV1alpha() {
        return ProtoReflectionService.newInstance();
    }

    String target() { return "localhost:" + port; }

    private ServerServiceDefinition service(Descriptors.ServiceDescriptor svc) {
        io.grpc.ServiceDescriptor.Builder sd = io.grpc.ServiceDescriptor.newBuilder(svc.getFullName())
                .setSchemaDescriptor(new ProtoServiceDescriptorSupplier() {
                    @Override public Descriptors.FileDescriptor getFileDescriptor() { return svc.getFile(); }
                    @Override public Descriptors.ServiceDescriptor getServiceDescriptor() { return svc; }
                });
        java.util.Map<String, io.grpc.MethodDescriptor<DynamicMessage, DynamicMessage>> mds = new java.util.LinkedHashMap<>();
        for (Descriptors.MethodDescriptor m : svc.getMethods()) {
            io.grpc.MethodDescriptor.MethodType type = m.isClientStreaming()
                    ? (m.isServerStreaming() ? io.grpc.MethodDescriptor.MethodType.BIDI_STREAMING : io.grpc.MethodDescriptor.MethodType.CLIENT_STREAMING)
                    : (m.isServerStreaming() ? io.grpc.MethodDescriptor.MethodType.SERVER_STREAMING : io.grpc.MethodDescriptor.MethodType.UNARY);
            io.grpc.MethodDescriptor<DynamicMessage, DynamicMessage> md = io.grpc.MethodDescriptor.<DynamicMessage, DynamicMessage>newBuilder()
                    .setType(type)
                    .setFullMethodName(io.grpc.MethodDescriptor.generateFullMethodName(svc.getFullName(), m.getName()))
                    .setRequestMarshaller(new GrpcInvoker.Marshaller(m.getInputType()))
                    .setResponseMarshaller(new GrpcInvoker.Marshaller(m.getOutputType()))
                    .build();
            mds.put(m.getName(), md);
            sd.addMethod(md);
        }
        ServerServiceDefinition.Builder def = ServerServiceDefinition.builder(sd.build());
        Descriptors.Descriptor item = svc.findMethodByName("GetItem").getOutputType();
        Descriptors.Descriptor echo = svc.findMethodByName("Echo").getOutputType();
        def.addMethod(mds.get("GetItem"), ServerCalls.asyncUnaryCall((req, out) -> {
            String id = str(req, "id");
            if (!id.equals("sku-1")) {
                out.onError(Status.NOT_FOUND.withDescription("no item " + id).asRuntimeException());
                return;
            }
            out.onNext(item(item, id, 0));
            out.onCompleted();
        }));
        def.addMethod(mds.get("ListItems"), ServerCalls.asyncServerStreamingCall((req, out) -> {
            int n = (Integer) req.getField(req.getDescriptorForType().findFieldByName("count"));
            for (int i = 0; i < n; i++) out.onNext(item(item, "sku-" + (i + 1), i));
            out.onCompleted();
        }));
        def.addMethod(mds.get("Ticks"), ServerCalls.asyncServerStreamingCall((req, out) -> {
            ServerCallStreamObserver<DynamicMessage> so = (ServerCallStreamObserver<DynamicMessage>) out;
            Thread t = new Thread(() -> {
                int i = 0;
                while (!so.isCancelled() && i < 100_000) {
                    try { so.onNext(item(item, "tick-" + (++i), i)); } catch (RuntimeException e) { return; }
                    try { Thread.sleep(2); } catch (InterruptedException e) { return; }
                }
            });
            t.setDaemon(true);
            t.start();
        }));
        def.addMethod(mds.get("Echo"), ServerCalls.asyncUnaryCall((req, out) -> {
            out.onNext(echo(echo, req));
            out.onCompleted();
        }));
        def.addMethod(mds.get("Slow"), ServerCalls.asyncUnaryCall((req, out) -> {
            long delay = (Long) req.getField(req.getDescriptorForType().findFieldByName("delay_ms"));
            try { Thread.sleep(delay); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            out.onNext(echo(echo, req));
            out.onCompleted();
        }));
        def.addMethod(mds.get("Upload"), ServerCalls.asyncClientStreamingCall(out -> new StreamObserver<DynamicMessage>() {
            @Override public void onNext(DynamicMessage value) {}
            @Override public void onError(Throwable t) {}
            @Override public void onCompleted() { out.onNext(DynamicMessage.getDefaultInstance(item)); out.onCompleted(); }
        }));
        return def.build();
    }

    private static DynamicMessage echo(Descriptors.Descriptor echo, DynamicMessage req) {
        Metadata h = HEADERS.get();
        String tenant = h == null ? null : h.get(Metadata.Key.of("x-tenant", Metadata.ASCII_STRING_MARSHALLER));
        String auth = h == null ? null : h.get(Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER));
        DynamicMessage.Builder b = DynamicMessage.newBuilder(echo).setField(echo.findFieldByName("text"), str(req, "text"));
        if (tenant != null) b.setField(echo.findFieldByName("tenant"), tenant);
        b.setField(echo.findFieldByName("authorized"), "Bearer s3cr3t-token".equals(auth));
        return b.build();
    }

    private static String str(DynamicMessage m, String field) {
        return (String) m.getField(m.getDescriptorForType().findFieldByName(field));
    }

    static DynamicMessage item(Descriptors.Descriptor item, String id, int i) {
        DynamicMessage.Builder b = DynamicMessage.newBuilder(item);
        b.setField(item.findFieldByName("id"), id);
        b.setField(item.findFieldByName("name"), "Item " + id);
        b.setField(item.findFieldByName("price_cents"), 1999L + i);
        b.setField(item.findFieldByName("category"), item.findFieldByName("category").getEnumType().findValueByName("BOOKS"));
        b.addRepeatedField(item.findFieldByName("tags"), "new");
        Descriptors.FieldDescriptor stock = item.findFieldByName("stock");
        DynamicMessage entry = DynamicMessage.newBuilder(stock.getMessageType())
                .setField(stock.getMessageType().findFieldByName("key"), "blr")
                .setField(stock.getMessageType().findFieldByName("value"), 7).build();
        b.addRepeatedField(stock, entry);
        Timestamp ts = Timestamp.newBuilder().setSeconds(1_700_000_000L).build();
        Descriptors.FieldDescriptor added = item.findFieldByName("added");
        b.setField(added, DynamicMessage.newBuilder(added.getMessageType())
                .setField(added.getMessageType().findFieldByName("seconds"), ts.getSeconds()).build());
        b.setField(item.findFieldByName("discount"), 12.5d);
        return b.build();
    }

    /** A throwaway self-signed certificate for localhost: [cert.pem, key.pem (PKCS#8)]. */
    static File[] selfSigned() throws Exception {
        File dir = Files.createTempDirectory("gatf-grpc-tls").toFile();
        File ks = new File(dir, "ks.p12");
        String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "s", "-keyalg", "RSA", "-keysize", "2048",
                "-dname", "CN=localhost", "-ext", "SAN=dns:localhost,ip:127.0.0.1", "-validity", "2", "-storetype", "PKCS12",
                "-keystore", ks.getPath(), "-storepass", "changeit", "-keypass", "changeit").redirectErrorStream(true).start();
        if (p.waitFor() != 0) throw new IllegalStateException("keytool failed");
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (FileInputStream in = new FileInputStream(ks)) { store.load(in, "changeit".toCharArray()); }
        Key key = store.getKey("s", "changeit".toCharArray());
        Certificate cert = store.getCertificate("s");
        File certPem = new File(dir, "cert.pem");
        File keyPem = new File(dir, "key.pem");
        Files.write(certPem.toPath(), pem("CERTIFICATE", cert.getEncoded()).getBytes(StandardCharsets.US_ASCII));
        Files.write(keyPem.toPath(), pem("PRIVATE KEY", key.getEncoded()).getBytes(StandardCharsets.US_ASCII));
        return new File[] { certPem, keyPem };
    }

    private static String pem(String type, byte[] der) {
        return "-----BEGIN " + type + "-----\n" + Base64.getMimeEncoder(64, new byte[] { '\n' }).encodeToString(der)
                + "\n-----END " + type + "-----\n";
    }

    @Override
    public void close() throws Exception {
        server.shutdownNow();
        server.awaitTermination(5, TimeUnit.SECONDS);
    }
}
