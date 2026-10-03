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
package com.gatf.executor.perf.metrics;

import java.net.URI;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

/**
 * Δ170: one configured destination: an encoder, a URL and headers, plus its push counters. Built by {@link #of}, which
 * refuses (with a reason, never an exception into the run) an unknown type or a non-http(s) URL. Header values are
 * registered as secrets and never appear in a log line or a stat. Pure apart from the transport it is given.
 */
public final class MetricsExporter {

    /** Header and query-parameter names whose values are secrets. */
    static final java.util.regex.Pattern SENSITIVE = java.util.regex.Pattern.compile(
            "(?i)p|u|pwd|pass.*|.*password.*|.*token.*|.*auth.*|.*key.*|.*secret.*|.*cred.*|.*cookie.*|sig|signature|sas|jwt|.*session.*");

    public final String name;
    public final URI url;
    final MetricsEncoder encoder;
    private final Map<String, String> headers;
    final AtomicLong sent = new AtomicLong(), failed = new AtomicLong(), points = new AtomicLong();

    MetricsExporter(String name, URI url, MetricsEncoder encoder, Map<String, String> userHeaders) {
        this.name = name;
        this.url = url;
        this.encoder = encoder;
        Map<String, String> h = new LinkedHashMap<String, String>(userHeaders == null ? Map.of() : userHeaders);
        h.putAll(encoder.headers());   // the protocol's own headers win
        this.headers = Collections.unmodifiableMap(h);
    }

    /**
     * The exporter for {@code c}, or null with the reason appended to {@code problems}. {@code env} resolves
     * {@code env:NAME} header values (System::getenv in production).
     */
    public static MetricsExporter of(LoadMetricsExporterConfig c, Function<String, String> env, List<String> problems) {
        if (c == null) return null;
        String type = c.getType() == null ? "" : c.getType().trim().toLowerCase();
        MetricsEncoder enc;
        switch (type) {
            case "otlp":
                enc = new OtlpJsonEncoder();
                break;
            case "prometheus":
            case "prometheus-remote-write":
            case "remote-write":
                enc = new PromRemoteWriteEncoder();
                break;
            case "influx":
            case "influxdb":
                enc = new InfluxLineEncoder();
                break;
            default:
                problems.add("unknown exporter type '" + MetricLabels.value(c.getType()) + "' (use otlp, prometheus or influx)");
                return null;
        }
        String name = c.getName() == null || c.getName().isBlank() ? enc.type() : MetricLabels.value(c.getName());
        Map<String, String> headers = new LinkedHashMap<String, String>();
        if (c.getHeaders() != null) {
            for (Map.Entry<String, String> e : c.getHeaders().entrySet()) {
                if (e.getKey() == null || e.getKey().isBlank() || e.getValue() == null) continue;
                String v = e.getValue().trim();
                boolean fromEnv = v.startsWith("env:");
                if (fromEnv) {
                    String var = v.substring(4).trim();
                    v = env.apply(var);
                    if (v == null || v.isEmpty()) {
                        problems.add(name + ": header " + e.getKey() + " reads environment variable " + var + ", which is not set");
                        continue;
                    }
                } else if (com.gatf.secret.SecretRef.present(v)) {   // Δ174b: ${secret:NAME|env:|file:|vault:…}, e.g. "Bearer ${secret:OTLP_TOKEN}"
                    if (com.gatf.secret.SecretRef.present(com.gatf.secret.SecretRef.TOKEN.matcher(v).replaceAll(""))) {
                        problems.add(name + ": header " + e.getKey() + " has a malformed ${secret:…} reference");
                        continue;
                    }
                    try {
                        v = com.gatf.secret.Secrets.expand(v);   // registers each value with the global Redactor
                    } catch (com.gatf.secret.SecretException se) {
                        problems.add(name + ": header " + e.getKey() + ": " + se.getMessage());   // names the ref, never a value
                        continue;
                    }
                    fromEnv = true;
                }
                if (fromEnv || SENSITIVE.matcher(e.getKey().trim()).matches()) MetricLabels.register(v);   // not e.g. X-Org: load
                headers.put(e.getKey().trim(), v);
            }
        }
        URI u;
        try {
            u = new URI(c.getUrl() == null ? "" : c.getUrl().trim());
        } catch (Exception e) {
            problems.add(name + ": the url does not parse");
            return null;
        }
        if (u.getScheme() == null || !(u.getScheme().equalsIgnoreCase("http") || u.getScheme().equalsIgnoreCase("https")) || u.getHost() == null) {
            problems.add(name + ": the url must be http(s)://host/...");
            return null;
        }
        if (u.getRawUserInfo() != null) MetricLabels.register(u.getRawUserInfo());
        if (u.getRawQuery() != null) {   // InfluxDB v1 takes u=/p=, some gateways token=/api_key=
            for (String kv : u.getRawQuery().split("&")) {
                int eq = kv.indexOf('=');
                if (eq > 0 && SENSITIVE.matcher(kv.substring(0, eq)).matches()) {
                    MetricLabels.register(kv.substring(eq + 1));
                }
            }
        }
        return new MetricsExporter(name, u, enc, headers);
    }

    /** The same exporter under another name (two exporters of one type get distinct stats keys). */
    MetricsExporter renamed(String newName) {
        return new MetricsExporter(newName, url, encoder, headers);
    }

    /** Where it pushes, safe to log: scheme, host, port and path only. */
    public String where() {
        return url.getScheme() + "://" + url.getHost() + (url.getPort() > 0 ? ":" + url.getPort() : "") + (url.getRawPath() == null ? "" : url.getRawPath());
    }

    Map<String, String> headers() {
        return headers;
    }

    public long sent() { return sent.get(); }
    public long failed() { return failed.get(); }
}
