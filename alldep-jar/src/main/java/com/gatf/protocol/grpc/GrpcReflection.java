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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import com.google.protobuf.ByteString;
import com.google.protobuf.DescriptorProtos.FileDescriptorProto;
import com.google.protobuf.InvalidProtocolBufferException;

import io.grpc.Channel;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.stub.StreamObserver;

/**
 * Δ165: asks a server for the files that define a service, over the gRPC server reflection protocol ({@code v1}, then
 * {@code v1alpha} when the server only has the older one). Everything is bounded: one stream per lookup, at most
 * {@value #MAX_FILES} files, and every wait ends at the deadline.
 */
public final class GrpcReflection {

    static final int MAX_FILES = 256;

    private GrpcReflection() {}

    /** One reflection protocol version, reduced to what the lookup needs. */
    private interface Proto {
        Exchange open(Channel ch, long deadlineMs, LinkedBlockingQueue<Object> inbox);
    }

    private interface Exchange {
        void symbol(String symbol);
        void file(String name);
        void listServices();
        void close();
    }

    /** A reply: files, an error, or a service list. */
    private static final class Reply {
        final List<ByteString> files = new ArrayList<>();
        int errorCode = -1;
        String errorMessage;
        final List<String> services = new ArrayList<>();
    }

    /** The descriptor files for {@code service} and everything it imports (well-known files may be left out). */
    public static List<FileDescriptorProto> fetch(Channel ch, String service, long deadlineMs) {
        try {
            return fetch(V1, ch, service, deadlineMs);
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() != Status.Code.UNIMPLEMENTED) throw failure(e, service);
        }
        try {
            return fetch(V1ALPHA, ch, service, deadlineMs);
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.UNIMPLEMENTED) {
                throw new IllegalStateException("the server does not offer gRPC reflection; set grpc.descriptorSet or grpc.protoFiles");
            }
            throw failure(e, service);
        }
    }

    private static RuntimeException failure(StatusRuntimeException e, String service) {
        return new IllegalStateException("gRPC reflection for " + service + " failed: " + e.getStatus().getCode()
                + (e.getStatus().getDescription() == null ? "" : " " + e.getStatus().getDescription()), e);
    }

    private static List<FileDescriptorProto> fetch(Proto proto, Channel ch, String service, long deadlineMs) {
        long end = System.currentTimeMillis() + deadlineMs;
        LinkedBlockingQueue<Object> inbox = new LinkedBlockingQueue<>();
        Exchange ex = proto.open(ch, deadlineMs, inbox);
        Map<String, FileDescriptorProto> got = new LinkedHashMap<>();
        try {
            ex.symbol(service);
            Reply r = await(inbox, end);
            if (r.errorCode == Status.Code.NOT_FOUND.value()) {
                ex.listServices();
                Reply list = await(inbox, end);
                // a short name (Shop) matches the one listed service whose last part it is (fixture.v1.Shop)
                List<String> match = new ArrayList<>();
                for (String s : list.services) if (s.equals(service) || s.endsWith("." + service)) match.add(s);
                if (match.size() != 1) {
                    throw new IllegalArgumentException("service " + service + (match.isEmpty() ? " not found by reflection" : " is ambiguous: " + match
                            + "; use the full name") + "; the server has " + list.services);
                }
                ex.symbol(match.get(0));
                r = await(inbox, end);
            }
            if (r.errorCode >= 0) {
                throw new IllegalStateException("reflection error for " + service + ": " + GrpcStatusNames.name(r.errorCode) + " " + r.errorMessage);
            }
            add(r, got);
            List<String> missing;
            while (!(missing = missing(got)).isEmpty()) {
                for (String name : missing) {
                    if (got.size() >= MAX_FILES) throw new IllegalStateException("reflection returned more than " + MAX_FILES + " files");
                    ex.file(name);
                    Reply fr = await(inbox, end);
                    if (fr.errorCode >= 0) {
                        if (GrpcSchema.WELL_KNOWN.containsKey(name)) {
                            got.put(name, null);        // bundled copy is used
                            continue;
                        }
                        throw new IllegalStateException("reflection cannot supply " + name + ": " + GrpcStatusNames.name(fr.errorCode) + " " + fr.errorMessage);
                    }
                    add(fr, got);
                    if (!got.containsKey(name)) got.put(name, null);
                }
            }
        } finally {
            ex.close();
        }
        List<FileDescriptorProto> out = new ArrayList<>();
        for (FileDescriptorProto p : got.values()) if (p != null) out.add(p);
        return out;
    }

    private static void add(Reply r, Map<String, FileDescriptorProto> got) {
        for (ByteString b : r.files) {
            try {
                FileDescriptorProto p = FileDescriptorProto.parseFrom(b);
                if (got.get(p.getName()) == null) got.put(p.getName(), p);
            } catch (InvalidProtocolBufferException e) {
                throw new IllegalStateException("reflection sent an unreadable descriptor: " + e.getMessage(), e);
            }
        }
    }

    private static List<String> missing(Map<String, FileDescriptorProto> got) {
        List<String> out = new ArrayList<>();
        for (FileDescriptorProto p : new ArrayList<>(got.values())) {
            if (p == null) continue;
            for (String d : p.getDependencyList()) {
                if (!got.containsKey(d) && !out.contains(d) && !GrpcSchema.WELL_KNOWN.containsKey(d)) out.add(d);
            }
        }
        return out;
    }

    private static Reply await(LinkedBlockingQueue<Object> inbox, long end) {
        long left = end - System.currentTimeMillis();
        Object o;
        try {
            o = left > 0 ? inbox.poll(left, TimeUnit.MILLISECONDS) : null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while waiting for gRPC reflection");
        }
        if (o == null) throw new StatusRuntimeException(Status.DEADLINE_EXCEEDED.withDescription("no reflection reply before the deadline"));
        if (o instanceof Throwable) {
            Status s = Status.fromThrowable((Throwable) o);
            throw new StatusRuntimeException(s);
        }
        if (o == END) throw new StatusRuntimeException(Status.UNAVAILABLE.withDescription("reflection stream ended early"));
        return (Reply) o;
    }

    private static final Object END = new Object();

    // ------------------------------------------------------------------ v1

    private static final Proto V1 = (ch, deadlineMs, inbox) -> {
        StreamObserver<io.grpc.reflection.v1.ServerReflectionRequest> req = io.grpc.reflection.v1.ServerReflectionGrpc.newStub(ch)
                .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                .serverReflectionInfo(new StreamObserver<io.grpc.reflection.v1.ServerReflectionResponse>() {
                    @Override public void onNext(io.grpc.reflection.v1.ServerReflectionResponse r) {
                        Reply out = new Reply();
                        if (r.hasErrorResponse()) { out.errorCode = r.getErrorResponse().getErrorCode(); out.errorMessage = r.getErrorResponse().getErrorMessage(); }
                        if (r.hasFileDescriptorResponse()) out.files.addAll(r.getFileDescriptorResponse().getFileDescriptorProtoList());
                        if (r.hasListServicesResponse()) for (io.grpc.reflection.v1.ServiceResponse s : r.getListServicesResponse().getServiceList()) out.services.add(s.getName());
                        inbox.add(out);
                    }
                    @Override public void onError(Throwable t) { inbox.add(t); }
                    @Override public void onCompleted() { inbox.add(END); }
                });
        return new Exchange() {
            public void symbol(String s) { req.onNext(io.grpc.reflection.v1.ServerReflectionRequest.newBuilder().setFileContainingSymbol(s).build()); }
            public void file(String n) { req.onNext(io.grpc.reflection.v1.ServerReflectionRequest.newBuilder().setFileByFilename(n).build()); }
            public void listServices() { req.onNext(io.grpc.reflection.v1.ServerReflectionRequest.newBuilder().setListServices("").build()); }
            public void close() { try { req.onCompleted(); } catch (RuntimeException ignored) { /* stream already failed */ } }
        };
    };

    // ------------------------------------------------------------------ v1alpha

    private static final Proto V1ALPHA = (ch, deadlineMs, inbox) -> {
        StreamObserver<io.grpc.reflection.v1alpha.ServerReflectionRequest> req = io.grpc.reflection.v1alpha.ServerReflectionGrpc.newStub(ch)
                .withDeadlineAfter(deadlineMs, TimeUnit.MILLISECONDS)
                .serverReflectionInfo(new StreamObserver<io.grpc.reflection.v1alpha.ServerReflectionResponse>() {
                    @Override public void onNext(io.grpc.reflection.v1alpha.ServerReflectionResponse r) {
                        Reply out = new Reply();
                        if (r.hasErrorResponse()) { out.errorCode = r.getErrorResponse().getErrorCode(); out.errorMessage = r.getErrorResponse().getErrorMessage(); }
                        if (r.hasFileDescriptorResponse()) out.files.addAll(r.getFileDescriptorResponse().getFileDescriptorProtoList());
                        if (r.hasListServicesResponse()) for (io.grpc.reflection.v1alpha.ServiceResponse s : r.getListServicesResponse().getServiceList()) out.services.add(s.getName());
                        inbox.add(out);
                    }
                    @Override public void onError(Throwable t) { inbox.add(t); }
                    @Override public void onCompleted() { inbox.add(END); }
                });
        return new Exchange() {
            public void symbol(String s) { req.onNext(io.grpc.reflection.v1alpha.ServerReflectionRequest.newBuilder().setFileContainingSymbol(s).build()); }
            public void file(String n) { req.onNext(io.grpc.reflection.v1alpha.ServerReflectionRequest.newBuilder().setFileByFilename(n).build()); }
            public void listServices() { req.onNext(io.grpc.reflection.v1alpha.ServerReflectionRequest.newBuilder().setListServices("").build()); }
            public void close() { try { req.onCompleted(); } catch (RuntimeException ignored) { /* stream already failed */ } }
        };
    };
}
