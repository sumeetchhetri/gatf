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

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.ZoneId;
import java.time.ZonedDateTime;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ196: when elastic workers apply, and validation / defaults of the workers block. */
class ElasticWorkerPlanTest {

    static ElasticWorkersConfig docker(int count) {
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("docker");
        w.setCount(count);
        return w;
    }

    @Test
    void appliesOnlyToRunsThatDistribute() {
        ElasticWorkersConfig w = docker(3);
        assertTrue(ElasticWorkerPlan.applies(w, true, 30000L, false, 10));
        assertTrue(ElasticWorkerPlan.applies(w, true, 30000L, true, null), "a selenium load run distributes at any user count");
        assertFalse(ElasticWorkerPlan.applies(w, true, 30000L, false, 1), "an API run with one user never distributes");
        assertFalse(ElasticWorkerPlan.applies(w, true, 10000L, false, 10), "the executor's gate is > 10000 ms");
        assertFalse(ElasticWorkerPlan.applies(w, false, 30000L, false, 10));
        assertFalse(ElasticWorkerPlan.applies(w, true, null, false, 10));
        assertFalse(ElasticWorkerPlan.applies(null, true, 30000L, false, 10));
    }

    @Test
    void runIdIsDnsSafeAndUnique() {
        ZonedDateTime t = ZonedDateTime.of(2026, 11, 16, 15, 31, 0, 0, ZoneId.of("Asia/Kolkata"));
        String a = ElasticWorkerPlan.newRunId(t, new SecureRandom());
        String b = ElasticWorkerPlan.newRunId(t, new SecureRandom());
        assertTrue(a.startsWith("20261116-100100-"), a);   // UTC
        assertTrue(ElasticWorkerPlan.DNS_LABEL.matcher(a).matches(), a);
        assertTrue(!a.equals(b) || a.length() == 22);
    }

    @Test
    void dockerDefaults(@TempDir Path tmp) throws Exception {
        Path jar = Files.createFile(tmp.resolve("gatf.jar"));
        WorkerSpec s = ElasticWorkerPlan.resolve(docker(3), "run1", false, jar.toString());
        assertEquals(WorkerSpec.Mode.DOCKER, s.mode());
        assertEquals(3, s.count());
        assertEquals(ElasticWorkerPlan.DEFAULT_DOCKER_IMAGE, s.image());
        assertEquals(jar.toAbsolutePath().toString(), s.jarHostPath());
        assertEquals("/opt/gatf/gatf.jar", s.imageJarPath());
        assertEquals(9567, s.port());
        assertEquals("127.0.0.1", s.publishHost());
        assertEquals(120, s.readyTimeoutSeconds());
        assertEquals("docker", s.binary());
        assertFalse(s.tls());
    }

    @Test
    void dockerWithAnImageHoldingTheJarMountsNothing() {
        ElasticWorkersConfig w = docker(2);
        w.setImage("registry.example.com/gatf-worker:5.0.1");
        WorkerSpec s = ElasticWorkerPlan.resolve(w, "run1", false, null);
        assertNull(s.jarHostPath());
    }

    @Test
    void dockerWithoutAJarIsRefused() {
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(docker(1), "run1", false, null));
        assertTrue(e.getMessage().contains("workers.jar"), e.getMessage());
    }

    @Test
    void kubernetesNeedsAnImage() {
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("k8s");
        w.setCount(2);
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "run1", false, "/x.jar"));
        w.setImage("gatf-worker:latest");
        WorkerSpec s = ElasticWorkerPlan.resolve(w, "run1", false, "/x.jar");
        assertEquals(WorkerSpec.Mode.KUBERNETES, s.mode());
        assertEquals("default", s.namespace());
        assertEquals("kubectl", s.binary());
        assertEquals(21600, s.maxLifetimeSeconds());
    }

    @Test
    void badModeAndCountAreRefused() {
        ElasticWorkersConfig w = docker(1);
        w.setMode("swarm");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r", false, "/x.jar"));
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(docker(0), "r", false, "/x.jar"));
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(docker(257), "r", false, "/x.jar"));
        ElasticWorkersConfig n = new ElasticWorkersConfig();
        n.setMode("docker");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(n, "r", false, "/x.jar"));
    }

    /** A config value must never become an extra CLI flag or escape a manifest field. */
    @Test
    void injectionShapedValuesAreRefused() {
        String[][] cases = {
            {"image", "--privileged"}, {"image", "img; rm -rf /"}, {"image", "img name"},
            {"network", "-v"}, {"network", "host --privileged"},
            {"publishHost", "-p"}, {"namespace", "Kube-System"}, {"namespace", "a b"},
            {"kubeContext", "--token=x"}, {"cpu", "1;"}, {"memory", "1Gi --x"},
            {"imageJarPath", "relative.jar"}, {"imageJarPath", "/opt/../etc/passwd"}, {"imageJarPath", "/a b.jar"},
            {"tlsKeyStoreType", "PKCS12 -x"}, {"tlsKeyStorePasswordEnv", "A-B"},
        };
        for (String[] c : cases) {
            ElasticWorkersConfig w = docker(1);
            w.setImage("gatf:1");
            switch (c[0]) {
                case "image" -> w.setImage(c[1]);
                case "network" -> w.setNetwork(c[1]);
                case "publishHost" -> w.setPublishHost(c[1]);
                case "namespace" -> { w.setMode("kubernetes"); w.setNamespace(c[1]); }
                case "kubeContext" -> { w.setMode("kubernetes"); w.setKubeContext(c[1]); }
                case "cpu" -> w.setCpu(c[1]);
                case "memory" -> w.setMemory(c[1]);
                case "imageJarPath" -> w.setImageJarPath(c[1]);
                case "tlsKeyStoreType" -> w.setTlsKeyStoreType(c[1]);
                case "tlsKeyStorePasswordEnv" -> w.setTlsKeyStorePasswordEnv(c[1]);
                default -> throw new AssertionError(c[0]);
            }
            assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r", false, null), c[0] + "=" + c[1]);
        }
    }

    @Test
    void tlsNeedsAKeystoreAndAPasswordEnv(@TempDir Path tmp) throws Exception {
        ElasticWorkersConfig w = docker(1);
        w.setImage("gatf:1");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r", true, null));
        assertTrue(e.getMessage().contains("tlsKeyStore"), e.getMessage());
        w.setTlsKeyStore(tmp.resolve("missing.p12").toString());
        w.setTlsKeyStorePasswordEnv("GATF_KS_PASS");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r", true, null));
        Path ks = Files.createFile(tmp.resolve("worker.p12"));
        w.setTlsKeyStore(ks.toString());
        WorkerSpec s = ElasticWorkerPlan.resolve(w, "r", true, null);
        assertTrue(s.tls());
        assertEquals(ks.toAbsolutePath().toString(), s.tlsKeyStoreHostPath());
        assertEquals("PKCS12", s.tlsKeyStoreType());
        // without TLS on the coordinator a configured keystore is not used
        assertNull(ElasticWorkerPlan.resolve(w, "r", false, null).tlsKeyStoreHostPath());
    }

    @Test
    void networkIsDockerOnlyAndClampsApply() {
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("kubernetes");
        w.setCount(1);
        w.setImage("gatf:1");
        w.setNetwork("gatf-net");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r", false, null));
        ElasticWorkersConfig d = docker(1);
        d.setImage("gatf:1");
        d.setReadyTimeoutSeconds(1);
        assertEquals(5, ElasticWorkerPlan.resolve(d, "r", false, null).readyTimeoutSeconds());
        d.setReadyTimeoutSeconds(99999);
        assertEquals(1800, ElasticWorkerPlan.resolve(d, "r", false, null).readyTimeoutSeconds());
        d.setMaxLifetimeSeconds(10);
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(d, "r", false, null));
    }
}
