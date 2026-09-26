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

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.JsonAutoDetect.Visibility;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonInclude.Include;
import com.fasterxml.jackson.dataformat.xml.annotation.JacksonXmlRootElement;

/**
 * Δ165: the {@code grpc} block of an API test case. When present, the case is a gRPC call instead of an HTTP request:
 * {@code content} is the request message as JSON, {@code headers} are sent as gRPC metadata, and the response message
 * (an array of messages for a server stream) is the JSON body that {@code expectedNodes} and workflow variables read.
 * Plain data only: no gRPC types here, so loading a case never loads the gRPC runtime.
 */
@JacksonXmlRootElement(localName = "grpc")
@JsonAutoDetect(getterVisibility=Visibility.NONE, fieldVisibility=Visibility.ANY, isGetterVisibility=Visibility.NONE)
@JsonInclude(value = Include.NON_NULL)
public class GrpcConfig implements Serializable {

    private static final long serialVersionUID = 1L;

    /** Server address: {@code host:port}, {@code grpc://host:port} (plaintext) or {@code grpcs://host:port} (TLS). Unset: the case's {@code baseUrl} host and port ({@code https} means TLS). Templated like other case values. */
    private String target;

    /** The method to call, {@code package.Service/Method} (also accepted: {@code package.Service.Method}, or {@code Service/Method} when that service name is unique). */
    private String method;

    /** Descriptor set file ({@code protoc --include_imports --descriptor_set_out=...}) describing the service. Resolved like other test resources. */
    private String descriptorSet;

    /** {@code .proto} files describing the service, parsed without {@code protoc}. Imports are looked up in {@code importPaths}, then next to the listed files; the well-known {@code google/protobuf} files are built in. */
    private List<String> protoFiles;

    /** Extra directories searched for {@code import}ed {@code .proto} files. */
    private List<String> importPaths;

    /** Use server reflection to find the method. Unset: on when neither {@code descriptorSet} nor {@code protoFiles} is given, off otherwise. */
    private Boolean reflection;

    /** Force TLS on ({@code true}) or off ({@code false}); unset: taken from the target scheme ({@code grpcs}/{@code https} = TLS). */
    private Boolean tls;

    /** PEM file of the CA certificate(s) that sign the server certificate; unset uses the JVM trust store. */
    private String caCert;

    /** PEM client certificate chain for mutual TLS (with {@code clientKey}). */
    private String clientCert;

    /** PEM (PKCS#8) client private key for mutual TLS (with {@code clientCert}). */
    private String clientKey;

    /** Skip server certificate verification (test servers with self-signed certificates only). */
    private boolean insecureSkipVerify;

    /** Overrides the {@code :authority} (and TLS host name) sent to the server. */
    private String authority;

    /** Call deadline in milliseconds. Zero or unset: the executor's {@code httpRequestTimeout}, else 30000. */
    private long deadlineMs;

    /** Expected gRPC status: a code name such as {@code OK} or {@code NOT_FOUND}, or its number. Default {@code OK}; any other status fails the case. */
    private String expectedStatus;

    /** Server streams: keep at most this many messages; if more arrive, cancel the stream and treat it as complete. Zero or unset = 1000. */
    private int maxMessages;

    /** Response JSON keeps the {@code .proto} field names ({@code user_id}) instead of lowerCamelCase ({@code userId}). */
    private boolean protoFieldNames;

    /** Response JSON leaves out fields that hold their default value (zero, empty, false); by default they are printed so assertions can see them. */
    private boolean omitDefaults;

    /** Request JSON may contain fields the message does not define (they are dropped); by default an unknown field fails the case. */
    private boolean ignoreUnknownFields;

    public String getTarget() { return target; }
    public void setTarget(String target) { this.target = target; }
    public String getMethod() { return method; }
    public void setMethod(String method) { this.method = method; }
    public String getDescriptorSet() { return descriptorSet; }
    public void setDescriptorSet(String descriptorSet) { this.descriptorSet = descriptorSet; }
    public List<String> getProtoFiles() { return protoFiles; }
    public void setProtoFiles(List<String> protoFiles) { this.protoFiles = protoFiles; }
    public List<String> getImportPaths() { return importPaths; }
    public void setImportPaths(List<String> importPaths) { this.importPaths = importPaths; }
    public Boolean getReflection() { return reflection; }
    public void setReflection(Boolean reflection) { this.reflection = reflection; }
    public Boolean getTls() { return tls; }
    public void setTls(Boolean tls) { this.tls = tls; }
    public String getCaCert() { return caCert; }
    public void setCaCert(String caCert) { this.caCert = caCert; }
    public String getClientCert() { return clientCert; }
    public void setClientCert(String clientCert) { this.clientCert = clientCert; }
    public String getClientKey() { return clientKey; }
    public void setClientKey(String clientKey) { this.clientKey = clientKey; }
    public boolean isInsecureSkipVerify() { return insecureSkipVerify; }
    public void setInsecureSkipVerify(boolean insecureSkipVerify) { this.insecureSkipVerify = insecureSkipVerify; }
    public String getAuthority() { return authority; }
    public void setAuthority(String authority) { this.authority = authority; }
    public long getDeadlineMs() { return deadlineMs; }
    public void setDeadlineMs(long deadlineMs) { this.deadlineMs = deadlineMs; }
    public String getExpectedStatus() { return expectedStatus; }
    public void setExpectedStatus(String expectedStatus) { this.expectedStatus = expectedStatus; }
    public int getMaxMessages() { return maxMessages; }
    public void setMaxMessages(int maxMessages) { this.maxMessages = maxMessages; }
    public boolean isProtoFieldNames() { return protoFieldNames; }
    public void setProtoFieldNames(boolean protoFieldNames) { this.protoFieldNames = protoFieldNames; }
    public boolean isOmitDefaults() { return omitDefaults; }
    public void setOmitDefaults(boolean omitDefaults) { this.omitDefaults = omitDefaults; }
    public boolean isIgnoreUnknownFields() { return ignoreUnknownFields; }
    public void setIgnoreUnknownFields(boolean ignoreUnknownFields) { this.ignoreUnknownFields = ignoreUnknownFields; }

    /** Reflection is used when asked for, or by default when no schema file is given. */
    public boolean useReflection() {
        if (reflection != null) return reflection;
        return !hasSchemaFiles();
    }

    public boolean hasSchemaFiles() {
        return (descriptorSet != null && !descriptorSet.trim().isEmpty()) || (protoFiles != null && !protoFiles.isEmpty());
    }

    /** Problems that make the block unusable, empty when it is fine. Pure: checked when the case is loaded. */
    public List<String> problems() {
        List<String> p = new ArrayList<>();
        if (method == null || method.trim().isEmpty()) {
            p.add("grpc.method is required (package.Service/Method)");
        }
        if (Boolean.FALSE.equals(reflection) && !hasSchemaFiles()) {
            p.add("grpc.reflection is false but neither grpc.descriptorSet nor grpc.protoFiles is set");
        }
        if ((clientCert == null) != (clientKey == null)) {
            p.add("grpc.clientCert and grpc.clientKey must be set together");
        }
        if (expectedStatus != null && !expectedStatus.trim().isEmpty() && GrpcStatusNames.code(expectedStatus) < 0) {
            p.add("grpc.expectedStatus is not a gRPC status: " + expectedStatus);
        }
        if (deadlineMs < 0) p.add("grpc.deadlineMs must not be negative");
        if (maxMessages < 0) p.add("grpc.maxMessages must not be negative");
        return p;
    }

    public GrpcConfig copy() {
        GrpcConfig c = new GrpcConfig();
        c.target = target; c.method = method; c.descriptorSet = descriptorSet;
        c.protoFiles = protoFiles == null ? null : new ArrayList<>(protoFiles);
        c.importPaths = importPaths == null ? null : new ArrayList<>(importPaths);
        c.reflection = reflection; c.tls = tls; c.caCert = caCert; c.clientCert = clientCert; c.clientKey = clientKey;
        c.insecureSkipVerify = insecureSkipVerify; c.authority = authority; c.deadlineMs = deadlineMs;
        c.expectedStatus = expectedStatus; c.maxMessages = maxMessages; c.protoFieldNames = protoFieldNames;
        c.omitDefaults = omitDefaults; c.ignoreUnknownFields = ignoreUnknownFields;
        return c;
    }

    @Override
    public String toString() {
        return "GrpcConfig[target=" + target + ", method=" + method + "]";
    }
}
