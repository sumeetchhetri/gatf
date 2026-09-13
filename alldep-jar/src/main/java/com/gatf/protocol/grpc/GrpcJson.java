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

import java.util.List;

import com.google.protobuf.Descriptors.Descriptor;
import com.google.protobuf.DynamicMessage;
import com.google.protobuf.InvalidProtocolBufferException;
import com.google.protobuf.Message;
import com.google.protobuf.util.JsonFormat;

/**
 * Δ165: request JSON to a protobuf message and response messages back to JSON, with protobuf's canonical JSON
 * mapping (int64 as strings, enums by name, bytes as base64, {@code Any} through the schema's type registry).
 * Pure: no network, no gRPC types.
 */
public final class GrpcJson {

    private final JsonFormat.Parser parser;
    private final JsonFormat.Printer printer;

    public GrpcJson(JsonFormat.TypeRegistry registry, boolean ignoreUnknownFields, boolean protoFieldNames, boolean omitDefaults) {
        JsonFormat.Parser p = JsonFormat.parser().usingTypeRegistry(registry);
        this.parser = ignoreUnknownFields ? p.ignoringUnknownFields() : p;
        JsonFormat.Printer pr = JsonFormat.printer().usingTypeRegistry(registry).sortingMapKeys();
        if (protoFieldNames) pr = pr.preservingProtoFieldNames();
        if (!omitDefaults) pr = pr.includingDefaultValueFields();
        this.printer = pr;
    }

    public static GrpcJson of(GrpcSchema schema, GrpcConfig cfg) {
        return new GrpcJson(schema.typeRegistry(), cfg.isIgnoreUnknownFields(), cfg.isProtoFieldNames(), cfg.isOmitDefaults());
    }

    /** A blank body is the empty message (every field at its default). */
    public DynamicMessage toMessage(Descriptor type, String json) {
        DynamicMessage.Builder b = DynamicMessage.newBuilder(type);
        if (json == null || json.trim().isEmpty()) return b.build();
        try {
            parser.merge(json, b);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalArgumentException("request JSON does not match " + type.getFullName() + ": " + e.getMessage(), e);
        }
        return b.build();
    }

    public String toJson(Message m) {
        try {
            return printer.print(m);
        } catch (InvalidProtocolBufferException e) {
            throw new IllegalStateException("cannot print " + m.getDescriptorForType().getFullName() + " as JSON: " + e.getMessage(), e);
        }
    }

    /** A JSON array of the messages, in order. */
    public String toJsonArray(List<? extends Message> ms) {
        StringBuilder b = new StringBuilder("[");
        for (int i = 0; i < ms.size(); i++) {
            if (i > 0) b.append(',');
            b.append(toJson(ms.get(i)));
        }
        return b.append(']').toString();
    }
}
