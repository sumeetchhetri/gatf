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

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Δ174b leak tests, metrics seams: a {@code ${secret:…}} exporter header is resolved through com.gatf.secret (and sent),
 * but the value never reaches a problem message, a tag ({@link MetricLabels}) or the logged target.
 */
class MetricsSecretLeakTest {

    static final String V = "lk174b-metrics-Bd8Lx3Wq6Ty1";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    static LoadMetricsExporterConfig cfg(String header, String value) {
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType("otlp");
        c.setUrl("https://otel.example.com/v1/metrics");
        Map<String, String> h = new LinkedHashMap<String, String>();
        h.put(header, value);
        c.setHeaders(h);
        return c;
    }

    @Test
    void secretRefHeaderIsResolvedAndNeverInTagsOrLogs() {
        SecretFixture.env("LK174B_OTLP", V);
        List<String> problems = new ArrayList<String>();
        MetricsExporter e = MetricsExporter.of(cfg("X-Scope", "Bearer ${secret:LK174B_OTLP}"), k -> null, problems);
        assertNotNull(e, String.valueOf(problems));
        assertEquals("Bearer " + V, e.headers().get("X-Scope"), "the real value is sent");
        assertTrue(problems.isEmpty(), String.valueOf(problems));
        assertFalse(SecretFixture.leaks(e.where(), V), e.where());
        assertEquals(MetricLabels.MASK, MetricLabels.value("tenant-" + V));
        String line = MetricLabels.mask("push to " + e.where() + " with " + V + " failed");
        assertFalse(SecretFixture.leaks(line, V), line);
    }

    @Test
    void tagsMaskAResolvedValueTheExporterNeverSaw() {
        String v = SecretFixture.resolve("LK174B_TAG", V);   // resolved elsewhere: not in MetricLabels' local registry
        assertEquals(MetricLabels.MASK, MetricLabels.value("tenant-" + v));
        String line = MetricLabels.mask("tenant " + v);
        assertFalse(SecretFixture.leaks(line, V), line);
    }

    @Test
    void malformedSecretRefIsAProblemNotALiteralHeader() {
        List<String> problems = new ArrayList<String>();
        MetricsExporter e = MetricsExporter.of(cfg("X-Scope", "Bearer ${secret:bad name}"), k -> null, problems);
        assertNotNull(e);
        assertNull(e.headers().get("X-Scope"));
        assertEquals(1, problems.size(), String.valueOf(problems));
        assertTrue(problems.get(0).contains("malformed"), problems.get(0));
    }

    @Test
    void missingSecretRefIsAProblemThatNamesTheRefOnly() {
        SecretFixture.env("LK174B_OTHER", V);
        List<String> problems = new ArrayList<String>();
        MetricsExporter e = MetricsExporter.of(cfg("Authorization", "${secret:LK174B_MISSING}"), k -> null, problems);
        assertNotNull(e);
        assertNull(e.headers().get("Authorization"));
        assertEquals(1, problems.size(), String.valueOf(problems));
        assertTrue(problems.get(0).contains("LK174B_MISSING"), problems.get(0));
        assertFalse(SecretFixture.leaks(problems.get(0), V), problems.get(0));
    }
}
