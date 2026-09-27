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
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfResponse;
import com.gatf.executor.core.TestCase;
import com.gatf.executor.report.TestCaseReport;
import com.gatf.executor.report.TestCaseReport.TestFailureReason;
import com.gatf.executor.report.TestCaseReport.TestStatus;
import com.gatf.executor.validator.JSONResponseValidator;
import com.gatf.selenium.trace.TraceRedact;
import com.google.protobuf.Descriptors;
import com.google.protobuf.DynamicMessage;

import io.grpc.ManagedChannel;
import io.grpc.Metadata;

/**
 * Δ165: runs an API test case that has a {@code grpc} block. Called from {@code TestCaseExecutorUtil.executeTestCase}
 * after the pre-hooks, in place of the HTTP request. The response (message JSON, or an array for a server stream) and
 * its metadata go through the same JSON validator as an HTTP JSON response, so {@code expectedNodes},
 * {@code #responseHeader[..]} nodes, workflow variables and logical validations work unchanged; the gRPC status is checked
 * against {@code grpc.expectedStatus} (default {@code OK}) instead of {@code expectedResCode}.
 */
public final class GrpcCaseExecutor {

    private static final Logger logger = LogManager.getLogger(GrpcCaseExecutor.class.getSimpleName());

    private static final JSONResponseValidator JSON_VALIDATOR = new JSONResponseValidator();

    /** Schemas per run (per context): reflection is asked once per server + service, files are parsed once. */
    private static final Map<AcceptanceTestContext, Map<String, GrpcSchema>> SCHEMAS = new WeakHashMap<>();

    static final long DEFAULT_DEADLINE_MS = 30_000;

    private GrpcCaseExecutor() {}

    public static CompletableFuture<TestCaseReport> execute(AcceptanceTestContext context, TestCase testCase,
            TestCaseReport report, long start) throws Exception {
        GrpcConfig cfg = testCase.getGrpc();
        report.setTestCase(testCase);
        report.setResponseContentType("application/json");
        List<String> problems = cfg.problems();
        if (!problems.isEmpty()) throw new IllegalArgumentException(String.join("; ", problems));
        if (testCase.getPerfConfig() != null && testCase.getPerfConfig().getType() != null
                && !testCase.getPerfConfig().getType().trim().isEmpty() && !testCase.getPerfConfig().getType().trim().equals("none")) {
            throw new IllegalArgumentException("perfConfig is not supported for gRPC cases yet (load engines speak HTTP)");
        }
        if (!testCase.isExternalApi() && !testCase.isDisablePreHooks() && testCase.getPreWaitMs() != null && testCase.getPreWaitMs() > 0) {
            Thread.sleep(testCase.getPreWaitMs());
        }

        GrpcTarget target = GrpcTarget.parse(template(context, testCase, cfg.getTarget()), testCase.getBaseUrl(), cfg.getTls());
        String authority = template(context, testCase, cfg.getAuthority());
        long deadline = deadlineMs(cfg, context);
        GrpcChannels.Lease lease = GrpcChannels.acquire(target, authority, tls(context, testCase, cfg, target));
        ManagedChannel ch = lease.channel();
        GrpcSchema schema;
        Descriptors.MethodDescriptor method;
        GrpcJson json;
        DynamicMessage request;
        Metadata md;
        try {
            schema = schema(context, testCase, cfg, target, authority, ch, deadline);
            method = schema.findMethod(cfg.getMethod());
            json = GrpcJson.of(schema, cfg);
            request = json.toMessage(method.getInputType(), testCase.getAcontent());
            md = GrpcInvoker.metadata(testCase.getHeaders());
        } catch (Exception | Error e) {
            lease.close();
            throw e;
        }

        String cmd = grpcurl(target, authority, method, testCase.getAcontent(), testCase.getHeaders(), cfg);
        report.setCurlCmd(cmd);
        if (testCase.isDetailedLog() || context.getGatfExecutorConfig().isDebugEnabled()) {
            logger.info("╭--- grpcurl (" + target + ")");
            logger.info(cmd);
            logger.info("╰--- (needs grpcurl; add -protoset/-proto when the server has no reflection)");
        }

        CompletableFuture<GrpcInvoker.Result> call;
        try {
            call = GrpcInvoker.call(ch, method, request, md, deadline, cfg.getMaxMessages());
        } catch (RuntimeException | Error e) {
            lease.close();
            throw e;
        }
        return call
                .handle((res, err) -> {
                    lease.close();
                    if (err != null) {
                        fail(report, testCase, err, start);
                    } else {
                        try {
                            finish(context, testCase, report, cfg, json, res, start);
                        } catch (Throwable t) {
                            fail(report, testCase, t, start);
                        }
                    }
                    return report;
                });
    }

    /** Applies a result to the report: body, metadata, the JSON validators, then the status check. */
    static void finish(AcceptanceTestContext context, TestCase testCase, TestCaseReport report, GrpcConfig cfg,
            GrpcJson json, GrpcInvoker.Result res, long start) {
        report.setExecutionTime(System.currentTimeMillis() - start);
        int code = res.status.getCode().value();
        report.setResponseStatusCode(code);
        String body = body(json, res);
        report.setResponseContentType("application/json");
        report.setResponseContent(body);
        Map<String, List<String>> headers = headers(res);
        report.setResHeaders(reportHeaders(headers));   // Δ174b: the validators below read the real values

        GatfResponse gresp = new Response(code, headers, body);
        JSON_VALIDATOR.validate(gresp, testCase, report, context);

        int expected = GrpcStatusNames.code(cfg.getExpectedStatus());
        if (expected != code) {
            String msg = "Expected gRPC status " + GrpcStatusNames.name(expected) + " but got " + GrpcStatusNames.name(code)
                    + (res.status.getDescription() == null ? "" : " (" + res.status.getDescription() + ")");
            report.setStatus(TestStatus.Failed.status);
            report.setFailureReason(TestFailureReason.InvalidStatusCode.status);
            String prev = report.getError();
            report.setError(prev == null || prev.trim().isEmpty() ? msg : msg + "; " + prev);
            testCase.setFailed(true);
        }
        if (!testCase.isExternalApi() && !testCase.isDisablePostHooks() && testCase.getPostWaitMs() != null && testCase.getPostWaitMs() > 0) {
            try { Thread.sleep(testCase.getPostWaitMs()); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
    }

    /** Unary OK: the message. Unary error: {@code {"grpcStatus","grpcMessage"}}. Server stream: an array of messages. */
    static String body(GrpcJson json, GrpcInvoker.Result res) {
        if (res.streaming) return json.toJsonArray(res.messages);
        if (!res.messages.isEmpty() && res.status.isOk()) return json.toJson(res.messages.get(0));
        Map<String, String> err = new LinkedHashMap<>();
        err.put("grpcStatus", GrpcStatusNames.name(res.status.getCode().value()));
        err.put("grpcMessage", res.status.getDescription() == null ? "" : res.status.getDescription());
        StringBuilder b = new StringBuilder("{");
        for (Map.Entry<String, String> e : err.entrySet()) {
            if (b.length() > 1) b.append(',');
            b.append('"').append(e.getKey()).append("\":").append(jsonString(e.getValue()));
        }
        return b.append('}').toString();
    }

    static String jsonString(String s) {
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 0x20) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.append('"').toString();
    }

    /** Response headers, then trailers, then {@code grpc-status} / {@code grpc-status-name} / {@code grpc-message}. */
    static Map<String, List<String>> headers(GrpcInvoker.Result res) {
        Map<String, List<String>> h = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        h.putAll(res.headers);
        for (Map.Entry<String, List<String>> e : res.trailers.entrySet()) {
            h.computeIfAbsent(e.getKey(), k -> new ArrayList<>()).addAll(e.getValue());
        }
        h.put("grpc-status", Collections.singletonList(String.valueOf(res.status.getCode().value())));
        h.put("grpc-status-name", Collections.singletonList(GrpcStatusNames.name(res.status.getCode().value())));
        if (res.status.getDescription() != null) h.put("grpc-message", Collections.singletonList(res.status.getDescription()));
        if (res.truncated) h.put("gatf-grpc-truncated", Collections.singletonList("true"));
        return h;
    }

    private static void fail(TestCaseReport report, TestCase testCase, Throwable err, long start) {
        Throwable e = err instanceof java.util.concurrent.CompletionException && err.getCause() != null ? err.getCause() : err;
        report.setExecutionTime(System.currentTimeMillis() - start);
        report.setStatus(TestStatus.Failed.status);
        report.setFailureReason(TestFailureReason.Exception.status);
        report.setError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        report.setErrorText(ExceptionUtils.getStackTrace(e));
        testCase.setFailed(true);
    }

    // ------------------------------------------------------------------ inputs

    /** Velocity-templates a value when it has a {@code $}; an empty evaluation (no variables in scope) keeps the original. */
    static String template(AcceptanceTestContext context, TestCase testCase, String value) {
        if (value == null || value.indexOf('$') < 0 || context == null || context.getWorkflowContextHandler() == null) return value;
        String v = context.getWorkflowContextHandler().evaluateTemplate(testCase, value, context);
        return v == null || v.isEmpty() ? value : v;
    }

    static long deadlineMs(GrpcConfig cfg, AcceptanceTestContext context) {
        if (cfg.getDeadlineMs() > 0) return cfg.getDeadlineMs();
        long http = context.getGatfExecutorConfig() == null ? 0 : context.getGatfExecutorConfig().getHttpRequestTimeout();
        return http > 0 ? http : DEFAULT_DEADLINE_MS;
    }

    private static GrpcChannels.Tls tls(AcceptanceTestContext context, TestCase testCase, GrpcConfig cfg, GrpcTarget target) {
        if (!target.tls) return null;
        return new GrpcChannels.Tls(file(context, testCase, cfg.getCaCert()), file(context, testCase, cfg.getClientCert()),
                file(context, testCase, cfg.getClientKey()), cfg.isInsecureSkipVerify());
    }

    /** A resource next to the case file, else resolved like other test resources; must exist. */
    static File file(AcceptanceTestContext context, TestCase testCase, String path) {
        if (path == null || path.trim().isEmpty()) return null;
        String p = path.trim();
        File f = null;
        if (testCase.getSourcefileName() != null) {
            File src = context.getResourceFile(testCase.getSourcefileName());
            if (src != null && src.getParentFile() != null && new File(src.getParentFile(), p).isFile()) f = new File(src.getParentFile(), p);
        }
        if (f == null) f = context.getResourceFile(p);
        if (f == null || !f.exists()) throw new IllegalArgumentException("gRPC file not found: " + p);
        return f;
    }

    private static GrpcSchema schema(AcceptanceTestContext context, TestCase testCase, GrpcConfig cfg, GrpcTarget target,
            String authority, ManagedChannel ch, long deadline) throws Exception {
        String key;
        List<File> protos = new ArrayList<>();
        List<File> roots = new ArrayList<>();
        File set = null;
        if (cfg.useReflection()) {
            key = "reflection " + target + " " + authority + " " + GrpcSchema.serviceOf(cfg.getMethod());
        } else {
            StringBuilder k = new StringBuilder("files");
            if (cfg.getDescriptorSet() != null && !cfg.getDescriptorSet().trim().isEmpty()) {
                set = file(context, testCase, cfg.getDescriptorSet());
                k.append(' ').append(set.getAbsolutePath()).append('@').append(set.lastModified());
            }
            if (cfg.getProtoFiles() != null) for (String p : cfg.getProtoFiles()) {
                File f = file(context, testCase, p);
                protos.add(f);
                k.append(' ').append(f.getAbsolutePath()).append('@').append(f.lastModified());
            }
            if (cfg.getImportPaths() != null) for (String p : cfg.getImportPaths()) {
                File d = file(context, testCase, p);
                if (!d.isDirectory()) throw new IllegalArgumentException("grpc.importPaths entry is not a directory: " + p);
                roots.add(d);
                k.append(" -I").append(d.getAbsolutePath());
            }
            key = k.toString();
        }
        synchronized (SCHEMAS) {
            GrpcSchema s = SCHEMAS.computeIfAbsent(context, c -> new LinkedHashMap<>()).get(key);
            if (s != null) return s;
        }
        GrpcSchema s;
        if (cfg.useReflection()) {
            s = GrpcSchema.link(GrpcReflection.fetch(ch, GrpcSchema.serviceOf(cfg.getMethod()), deadline), null);
        } else if (set != null && protos.isEmpty()) {
            try (InputStream in = new FileInputStream(set)) { s = GrpcSchema.fromDescriptorSet(in); }
        } else if (set == null) {
            s = GrpcSchema.fromProtoFiles(protos, roots);
        } else {
            GrpcSchema a;
            try (InputStream in = new FileInputStream(set)) { a = GrpcSchema.fromDescriptorSet(in); }
            GrpcSchema b = GrpcSchema.fromProtoFiles(protos, roots);
            List<com.google.protobuf.DescriptorProtos.FileDescriptorProto> all = new ArrayList<>();
            for (Descriptors.FileDescriptor f : a.files()) all.add(f.toProto());
            for (Descriptors.FileDescriptor f : b.files()) all.add(f.toProto());
            s = GrpcSchema.link(all, null);
        }
        synchronized (SCHEMAS) {
            SCHEMAS.computeIfAbsent(context, c -> new LinkedHashMap<>()).put(key, s);
        }
        return s;
    }

    /**
     * The equivalent grpcurl command, for the report (like the cURL line of an HTTP case). Sensitive metadata values
     * are redacted; Δ174b: so is any resolved {@code ${secret:…}} value (global {@link com.gatf.secret.Redactor}).
     */
    static String grpcurl(GrpcTarget target, String authority, Descriptors.MethodDescriptor m, String body,
            Map<String, String> headers, GrpcConfig cfg) {
        StringBuilder b = new StringBuilder("grpcurl");
        if (!target.tls) b.append(" -plaintext");
        else if (cfg.isInsecureSkipVerify()) b.append(" -insecure");
        if (authority != null && !authority.trim().isEmpty()) b.append(" -authority ").append(shq(authority.trim()));
        if (headers != null) for (Map.Entry<String, String> e : headers.entrySet()) {
            if (e.getKey() == null || GrpcInvoker.reserved(e.getKey())) continue;
            String name = e.getKey().trim().toLowerCase(Locale.ROOT);
            b.append(" -H ").append(shq(name + ": " + TraceRedact.headerValue(name, e.getValue())));
        }
        if (body != null && !body.trim().isEmpty()) b.append(" -d ").append(shq(body.trim()));
        b.append(' ').append(target.authority()).append(' ').append(m.getService().getFullName()).append('/').append(m.getName());
        return com.gatf.secret.Redactor.mask(b.toString());   // Δ174b
    }

    /** Δ174b: response metadata as the report keeps it, with resolved {@code ${secret:…}} values masked. */
    static Map<String, List<String>> reportHeaders(Map<String, List<String>> headers) {
        if (headers == null || !com.gatf.secret.Redactor.active()) return headers;
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> e : headers.entrySet()) {
            List<String> vs = new ArrayList<>();
            if (e.getValue() != null) for (String v : e.getValue()) vs.add(com.gatf.secret.Redactor.mask(v));
            out.put(e.getKey(), vs);
        }
        return out;
    }

    private static String shq(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    /** The gRPC result as the response the validators read. */
    static final class Response implements GatfResponse {
        private final int code;
        private final Map<String, List<String>> headers;
        private final String body;
        Response(int code, Map<String, List<String>> headers, String body) {
            this.code = code; this.headers = headers; this.body = body;
        }
        @Override public int code() { return code; }
        @Override public String header(String name) {
            List<String> v = headers(name);
            return v.isEmpty() ? null : v.get(0);
        }
        @Override public List<String> headers(String name) {
            List<String> v = name == null ? null : headers.get(name);
            return v == null ? Collections.emptyList() : v;
        }
        @Override public Map<String, List<String>> headersMultimap() { return headers; }
        @Override public String bodyString() { return body; }
        @Override public void closeBody() { /* nothing held */ }
    }
}
