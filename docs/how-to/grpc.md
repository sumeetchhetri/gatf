---
title: Test gRPC services
sidebar_position: 29
---

# Test gRPC services

An API test case with a `grpc` block calls a gRPC method instead of sending an HTTP request. The request is written as JSON in `content`, `headers` are sent as gRPC metadata, and the response message comes back as JSON, so `expectedNodes` and workflow variables work as they do for a JSON API. Unary and server-streaming methods are supported.

GATF finds the method through the server's reflection service, or from a descriptor set or `.proto` files when the server has no reflection. You do not need generated code or `protoc`.

```xml title="tests/shop.xml"
<TestCases>
  <TestCase>
    <name>Get an item</name>
    <grpc>
      <target>grpc://localhost:50051</target>
      <method>shop.v1.Shop/GetItem</method>
    </grpc>
    <headers>
      <x-tenant>acme</x-tenant>
    </headers>
    <content>{"id": "sku-1"}</content>
    <expectedNodes>
      <string>name</string>
    </expectedNodes>
    <workflowContextParameterMap>
      <itemName>name</itemName>
    </workflowContextParameterMap>
  </TestCase>
  <TestCase>
    <name>List items (server stream)</name>
    <grpc>
      <target>grpc://localhost:50051</target>
      <method>shop.v1.Shop/ListItems</method>
      <protoFiles>
        <protoFiles>protos/shop/v1/shop.proto</protoFiles>
      </protoFiles>
      <importPaths>
        <importPaths>protos</importPaths>
      </importPaths>
    </grpc>
    <content>{"count": 3}</content>
    <expectedNodes>
      <string>$[2].id</string>
    </expectedNodes>
  </TestCase>
  <TestCase>
    <name>Unknown item is NOT_FOUND</name>
    <grpc>
      <target>grpc://localhost:50051</target>
      <method>shop.v1.Shop/GetItem</method>
      <expectedStatus>NOT_FOUND</expectedStatus>
    </grpc>
    <content>{"id": "nope"}</content>
    <expectedNodes>
      <string>#responseHeader[grpc-status-name],==,NOT_FOUND</string>
    </expectedNodes>
  </TestCase>
</TestCases>
```

## What the response looks like

| Call | Response body | Status |
|---|---|---|
| Unary, status `OK` | The response message as JSON | `grpc.expectedStatus`, default `OK`; any other status fails the case |
| Unary, any other status | `{"grpcStatus": "NOT_FOUND", "grpcMessage": "..."}` | as above |
| Server stream | A JSON array of the messages received | as above |

Messages use protobuf's JSON mapping: lowerCamelCase field names (`protoFieldNames` keeps the `.proto` names), 64-bit integers as strings, enums by name. Fields at their default value are printed unless `omitDefaults` is set. The response headers hold the server's headers and trailers plus `grpc-status` (the number), `grpc-status-name` and `grpc-message`, so `#responseHeader[...]` nodes can check them. `expectedResCode` is not used for gRPC cases.

## Where the method comes from

- **Reflection** (default when no schema file is set): the server must run the gRPC reflection service (v1 or v1alpha).
- **`descriptorSet`**: a file made with `protoc --include_imports --descriptor_set_out=shop.protoset shop.proto`.
- **`protoFiles`**: `.proto` files, parsed by GATF. Imports are looked up in `importPaths`, then next to the listed files. `google/protobuf/*.proto` are built in. Groups and editions need a descriptor set instead.

Paths are resolved next to the test case file first, then like other test resources.

## Connection settings

- `target`: `host:port`, `grpc://host:port` (plaintext) or `grpcs://host:port` (TLS). When it is blank, the host and port of `baseUrl` are used, and `https` means TLS. `${...}` variables work.
- `tls`, `caCert`, `clientCert` + `clientKey` (mutual TLS; PEM files, the key in PKCS#8 form: convert one with `openssl pkcs8 -topk8 -nocrypt -in key.pem -out key-pkcs8.pem`), `insecureSkipVerify` (self-signed test servers only), `authority`.
- `deadlineMs`: the call deadline. The default is the executor's `httpRequestTimeout`, or 30 seconds when that is not set.
- `maxMessages`: a server stream keeps at most this many messages (default 1000). If the server sends more, the client cancels the stream, treats it as complete with status `OK` and adds the `gatf-grpc-truncated: true` response header.

The report shows an equivalent `grpcurl` command in place of the cURL line, with the values of `authorization`, cookie and token-like metadata redacted. The report's request-headers section lists the case's headers as written, as it does for HTTP cases, so take secrets from variables rather than writing them into the case.

Not supported yet: client-streaming and bidirectional methods, and `perfConfig` load runs of gRPC cases. Field reference: [`GrpcConfig`](../reference/test-case-model.md#grpcconfig).
