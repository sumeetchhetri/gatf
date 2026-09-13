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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.ExtensionRegistry;

import io.grpc.CallOptions;
import io.grpc.Channel;
import io.grpc.ClientCall;
import io.grpc.Metadata;
import io.grpc.MethodDescriptor;
import io.grpc.Status;

/**
 * Δ165: one dynamic call (unary or server streaming) built from a protobuf method descriptor, so no generated stubs
 * are needed. Never blocks: the result completes from gRPC's callbacks, and the deadline bounds the whole call.
 * Server streams keep at most {@code maxMessages} messages; when one more arrives the client cancels and the result is
 * marked truncated (the status reported is then OK, since the stream was ended on purpose; a status the server would
 * have sent later is not seen).
 */
public final class GrpcInvoker {

    /** What came back. Metadata keys are lower-case; {@code -bin} values are base64. */
    public static final class Result {
        public final Status status;
        public final List<DynamicMessage> messages;
        public final Map<String, List<String>> headers;
        public final Map<String, List<String>> trailers;
        public final boolean truncated;
        public final boolean streaming;
        Result(Status status, List<DynamicMessage> messages, Map<String, List<String>> headers,
                Map<String, List<String>> trailers, boolean truncated, boolean streaming) {
            this.status = status;
            this.messages = messages;
            this.headers = headers;
            this.trailers = trailers;
            this.truncated = truncated;
            this.streaming = streaming;
        }
    }

    private GrpcInvoker() {}

    /** Metadata names gRPC or HTTP/2 owns; a case header with one of these names is not sent. */
    static boolean reserved(String name) {
        String n = name.toLowerCase(Locale.ROOT);
        return n.startsWith(":") || n.startsWith("grpc-") || n.equals("content-type") || n.equals("te") || n.equals("host")
                || n.equals("connection") || n.equals("content-length") || n.equals("transfer-encoding")
                || n.equals("user-agent") || n.equals("upgrade") || n.equals("keep-alive") || n.equals("proxy-connection");
    }

    /** Case headers as gRPC metadata: names lower-cased, {@code -bin} values base64-decoded, reserved names dropped. */
    public static Metadata metadata(Map<String, String> headers) {
        Metadata md = new Metadata();
        if (headers == null) return md;
        for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() == null || reserved(e.getKey())) continue;
            String name = e.getKey().trim().toLowerCase(Locale.ROOT);
            String value = e.getValue() == null ? "" : e.getValue();
            try {
                if (name.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                    md.put(Metadata.Key.of(name, Metadata.BINARY_BYTE_MARSHALLER), Base64.getDecoder().decode(value.trim()));
                } else {
                    md.put(Metadata.Key.of(name, Metadata.ASCII_STRING_MARSHALLER), value);
                }
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("header '" + e.getKey() + "' cannot be sent as gRPC metadata: " + ex.getMessage(), ex);
            }
        }
        return md;
    }

    static Map<String, List<String>> toMap(Metadata md) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        if (md == null) return out;
        for (String k : md.keys()) {
            List<String> vs = new ArrayList<>();
            if (k.endsWith(Metadata.BINARY_HEADER_SUFFIX)) {
                Iterable<byte[]> it = md.getAll(Metadata.Key.of(k, Metadata.BINARY_BYTE_MARSHALLER));
                if (it != null) for (byte[] b : it) vs.add(Base64.getEncoder().encodeToString(b));
            } else {
                Iterable<String> it = md.getAll(Metadata.Key.of(k, Metadata.ASCII_STRING_MARSHALLER));
                if (it != null) for (String s : it) vs.add(s);
            }
            out.put(k, vs);
        }
        return out;
    }

    /** Marshals {@link DynamicMessage}s of one type. */
    static final class Marshaller implements MethodDescriptor.Marshaller<DynamicMessage> {
        private final Descriptors.Descriptor type;
        Marshaller(Descriptors.Descriptor type) { this.type = type; }
        @Override public InputStream stream(DynamicMessage value) { return new ByteArrayInputStream(value.toByteArray()); }
        @Override public DynamicMessage parse(InputStream in) {
            try {
                return DynamicMessage.parseFrom(type, in, ExtensionRegistry.getEmptyRegistry());
            } catch (IOException e) {
                throw Status.INTERNAL.withDescription("cannot decode " + type.getFullName() + ": " + e.getMessage()).withCause(e).asRuntimeException();
            }
        }
    }

    public static MethodDescriptor<DynamicMessage, DynamicMessage> descriptor(Descriptors.MethodDescriptor m) {
        if (m.isClientStreaming()) {
            throw new IllegalArgumentException(m.getFullName() + " is " + (m.isServerStreaming() ? "bidirectional" : "client")
                    + " streaming; GATF calls unary and server-streaming methods");
        }
        return MethodDescriptor.<DynamicMessage, DynamicMessage>newBuilder()
                .setType(m.isServerStreaming() ? MethodDescriptor.MethodType.SERVER_STREAMING : MethodDescriptor.MethodType.UNARY)
                .setFullMethodName(MethodDescriptor.generateFullMethodName(m.getService().getFullName(), m.getName()))
                .setRequestMarshaller(new Marshaller(m.getInputType()))
                .setResponseMarshaller(new Marshaller(m.getOutputType()))
                .build();
    }

    public static CompletableFuture<Result> call(Channel ch, Descriptors.MethodDescriptor m, DynamicMessage request,
            Metadata md, long deadlineMs, int maxMessages) {
        MethodDescriptor<DynamicMessage, DynamicMessage> desc = descriptor(m);
        boolean streaming = m.isServerStreaming();
        int cap = maxMessages > 0 ? maxMessages : 1000;
        CompletableFuture<Result> out = new CompletableFuture<>();
        ClientCall<DynamicMessage, DynamicMessage> call = ch.newCall(desc,
                CallOptions.DEFAULT.withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS));
        List<DynamicMessage> msgs = Collections.synchronizedList(new ArrayList<>());
        Object[] headers = new Object[1];
        boolean[] truncated = new boolean[1];
        call.start(new ClientCall.Listener<DynamicMessage>() {
            @Override public void onHeaders(Metadata h) { headers[0] = h; }
            @Override public void onMessage(DynamicMessage message) {
                if (msgs.size() < cap) {
                    msgs.add(message);
                    call.request(1);
                } else if (!truncated[0]) {
                    // a message beyond the cap: stop here. A stream that ends exactly at the cap is not truncated.
                    truncated[0] = true;
                    call.cancel("gatf: maxMessages (" + cap + ") reached", null);
                }
            }
            @Override public void onClose(Status status, Metadata trailers) {
                Status s = truncated[0] && status.getCode() == Status.Code.CANCELLED ? Status.OK : status;
                out.complete(new Result(s, new ArrayList<>(msgs), toMap((Metadata) headers[0]), toMap(trailers), truncated[0], streaming));
            }
        }, md);
        call.request(1);
        call.sendMessage(request);
        call.halfClose();
        return out;
    }
}
