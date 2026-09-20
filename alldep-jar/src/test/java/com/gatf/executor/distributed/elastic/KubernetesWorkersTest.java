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
package com.gatf.executor.distributed.elastic;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.distributed.DistributedTransport;

/**
 * Δ196 (R2): the Kubernetes mode against a scripted kubectl: Secret from files, Job manifest on stdin, readiness from
 * pod status, teardown by name and by label. The live kind/minikube run is Sumeet's.
 */
class KubernetesWorkersTest {

    @TempDir
    Path tmp;
    final AtomicLong now = new AtomicLong();
    final List<String> calls = new ArrayList<>();
    final List<String> log = new ArrayList<>();
    String manifest;

    @AfterEach
    void clear() {
        DistributedTransport.setRunSecret(null);
        System.clearProperty("gatf.dist.secret");
    }

    GatfExecutorConfig config(int count) {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setSeleniumExecutor(true);
        c.setLoadTestingEnabled(true);
        c.setLoadTestingTime(60000L);
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("kubernetes");
        w.setCount(count);
        w.setImage("ghcr.io/acme/gatf-worker:5.0.1");
        w.setNamespace("load");
        w.setReadyTimeoutSeconds(30);
        c.setWorkers(w);
        return c;
    }

    /** A kubectl whose pods become ready after {@code readyAfter} polls (or fail / never). */
    ProcessRunner kubectl(int readyAfter, String podState, boolean applyFails) {
        AtomicInteger polls = new AtomicInteger();
        return (argv, stdin, t) -> {
            String line = String.join(" ", argv);
            calls.add(line);
            if (line.contains(" apply -f -")) {
                manifest = new String(stdin, StandardCharsets.UTF_8);
                return applyFails ? new ProcessRunner.Result(1, "error: forbidden") : new ProcessRunner.Result(0, "job.batch/x created");
            }
            if (line.contains(" get pods ")) {
                int p = polls.incrementAndGet();
                if (p < readyAfter || readyAfter < 0) return new ProcessRunner.Result(0, "10.244.0.5 False " + podState + "\n");
                return new ProcessRunner.Result(0, "10.244.0.5 True Running\n10.244.0.6 True Running\n");
            }
            if (line.contains(" logs ")) return new ProcessRunner.Result(0, "[pod/x] Exception in thread main\n");
            return new ProcessRunner.Result(0, "");
        };
    }

    ElasticWorkerSession.Deps deps(ProcessRunner r) {
        return new ElasticWorkerSession.Deps(r, now::get, ms -> now.addAndGet(ms), n -> null, null, tmp, log::add, false);
    }

    @Test
    void jobRunsAndIsDeleted() throws Exception {
        GatfExecutorConfig c = config(2);
        String secret;
        try (ElasticWorkerSession s = ElasticWorkerSession.open(c, true, deps(kubectl(3, "Pending", false)))) {
            secret = DistributedTransport.secret();
            assertEquals(List.of("10.244.0.5@9567", "10.244.0.6@9567"), s.nodes());
            String run = s.spec().runId();
            assertTrue(calls.get(0).startsWith("kubectl -n load create secret generic gatf-workers-" + run + " --from-file=secret="), calls.get(0));
            assertTrue(calls.get(1).contains("label secret gatf-workers-" + run + " gatf.io/elastic=true gatf.io/run=" + run), calls.get(1));
            JsonNode job = new ObjectMapper().readTree(manifest);
            assertEquals("Job", job.path("kind").asText());
            assertEquals(2, job.path("spec").path("parallelism").asInt());
            assertFalse(manifest.contains(secret), "no secret in the manifest");
        }
        String last2 = String.join("\n", calls.subList(calls.size() - 2, calls.size()));
        assertTrue(last2.contains("delete job/gatf-workers-"), last2);
        assertTrue(last2.contains("delete job,pod,secret -l gatf.io/run="), last2);
        for (String l : calls) assertFalse(l.contains(secret), l);
        for (String l : log) assertFalse(l.contains(secret), l);
        assertNull(c.getDistributedNodes());
    }

    @Test
    void aFailedPodStopsWaitingAndTearsDown() {
        GatfExecutorConfig c = config(2);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ElasticWorkerSession.open(c, true, deps(kubectl(-1, "Failed", false))));
        assertTrue(e.getMessage().contains("a worker pod failed"), e.getMessage());
        assertTrue(e.getMessage().contains("Exception in thread main"), "pod logs in the error");
        assertTrue(calls.stream().anyMatch(l -> l.contains("delete job,pod,secret -l")));
    }

    @Test
    void aRefusedApplyStillDeletesTheSecret() {
        GatfExecutorConfig c = config(2);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ElasticWorkerSession.open(c, true, deps(kubectl(1, "Running", true))));
        assertTrue(e.getMessage().contains("forbidden"), e.getMessage());
        assertTrue(calls.stream().anyMatch(l -> l.contains("delete job/gatf-workers-") && l.contains("secret/gatf-workers-")));
    }

    @Test
    void notReadyInTime() {
        GatfExecutorConfig c = config(2);
        IllegalStateException e = assertThrows(IllegalStateException.class,
                () -> ElasticWorkerSession.open(c, true, deps(kubectl(-1, "Pending", false))));
        assertTrue(e.getMessage().contains("not ready after 30s: 0 of 2"), e.getMessage());
        assertTrue(now.get() >= 30000);
    }
}
