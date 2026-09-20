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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/** Δ196 (R1): the worker command line, docker/kubectl argument lists and the Kubernetes Job manifest. */
class WorkerCommandsTest {

    static WorkerSpec docker(String network, boolean tls) {
        return new WorkerSpec("20261116-100100-abc123", WorkerSpec.Mode.DOCKER, 3, "eclipse-temurin:21-jre", "/home/u/gatf.jar",
                "/opt/gatf/gatf.jar", 9567, network, "127.0.0.1", "default", null, "500m", "1Gi", 120, 21600, tls,
                tls ? "/home/u/w.p12" : null, "PKCS12", tls ? "KS_PASS" : null, "docker");
    }

    static WorkerSpec k8s(boolean tls) {
        return new WorkerSpec("20261116-100100-abc123", WorkerSpec.Mode.KUBERNETES, 4, "ghcr.io/acme/gatf-worker:5.0.1", null,
                "/opt/gatf/gatf.jar", 9567, null, "127.0.0.1", "load", "kind-kind", "2", "2Gi", 120, 3600, tls,
                tls ? "/home/u/w.p12" : null, "PKCS12", tls ? "KS_PASS" : null, "kubectl");
    }

    @Test
    void workerRunsTheListenerWithTheSecretFromAFile() {
        List<String> a = WorkerCommands.workerJavaArgv(docker(null, false));
        assertEquals(List.of("java", "-XX:MaxRAMPercentage=75", "-Dgatf.console.level=info", "-Dgatf.log.dir=/tmp/gatf-logs",
                "-Dgatf.dist.secretFile=/run/secrets/gatf/secret", "-jar", "/opt/gatf/gatf.jar", "-listener", "9567", "/tmp"), a);
        assertFalse(String.join(" ", a).contains("gatf.dist.secret="), "never the secret value itself");

        List<String> t = WorkerCommands.workerJavaArgv(docker(null, true));
        assertTrue(t.contains("-Dgatf.dist.tls=true"));
        assertTrue(t.contains("-Dgatf.dist.keyStore=/run/secrets/gatf/keystore"));
        assertTrue(t.contains("-Dgatf.dist.keyStorePasswordFile=/run/secrets/gatf/keystore-pass"));
        assertFalse(String.join(" ", t).contains("javax.net.ssl.keyStorePassword"));
    }

    @Test
    void dockerRunPublishesOnLoopbackLabelsAndMountsReadOnly() {
        List<String> a = WorkerCommands.dockerRun(docker(null, false), 1, "/tmp/gatf-elastic-x");
        String s = String.join(" ", a);
        assertEquals(List.of("docker", "run", "-d", "--name", "gatf-worker-20261116-100100-abc123-1"), a.subList(0, 5));
        assertTrue(s.contains("--label gatf.io/elastic=true --label gatf.io/run=20261116-100100-abc123"), s);
        assertTrue(s.contains("-p 127.0.0.1::9567"), s);
        assertTrue(s.contains("--cpus 0.5 --memory 1g"), s);
        assertTrue(s.contains("--mount type=bind,src=/tmp/gatf-elastic-x,dst=/run/secrets/gatf,readonly"), s);
        assertTrue(s.contains("--mount type=bind,src=/home/u/gatf.jar,dst=/opt/gatf/gatf.jar,readonly"), s);
        assertTrue(s.contains("--entrypoint java eclipse-temurin:21-jre -XX:MaxRAMPercentage=75"), s);
        assertTrue(s.endsWith("-listener 9567 /tmp"), s);
        assertFalse(a.contains("-e") || a.contains("--env") || s.contains("--env-file"), "no environment variables at all");
        // the image comes after every docker flag: nothing after it is parsed by docker
        assertTrue(a.indexOf("eclipse-temurin:21-jre") > a.lastIndexOf("--mount"));
    }

    @Test
    void dockerRunOnANetworkPublishesNothing() {
        String s = String.join(" ", WorkerCommands.dockerRun(docker("gatf-net", false), 0, "/tmp/d"));
        assertTrue(s.contains("--network gatf-net"), s);
        assertFalse(s.contains(" -p "), s);
        assertEquals("gatf-worker-20261116-100100-abc123-0@9567", WorkerCommands.dockerNode(docker("gatf-net", false), 0, null));
    }

    @Test
    void secretDirWithACommaIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> WorkerCommands.dockerRun(docker(null, false), 0, "/tmp/a,dst=/etc"));
    }

    @Test
    void publishedPortParsing() {
        WorkerSpec s = docker(null, false);
        assertEquals("127.0.0.1@49153", WorkerCommands.dockerNode(s, 0, "127.0.0.1:49153\n"));
        assertEquals("127.0.0.1@49153", WorkerCommands.dockerNode(s, 0, "0.0.0.0:49153\n[::]:49153\n"));
        assertEquals("::1@49160", WorkerCommands.dockerNode(s, 0, "[::1]:49160"));
        assertThrows(IllegalStateException.class, () -> WorkerCommands.dockerNode(s, 0, "Error: No public port '9567/tcp' published"));
        assertThrows(IllegalStateException.class, () -> WorkerCommands.dockerNode(s, 0, ""));
    }

    @Test
    void dockerUnitConversions() {
        assertEquals("0.5", WorkerCommands.dockerCpus("500m"));
        assertEquals("0.25", WorkerCommands.dockerCpus("250m"));
        assertEquals("2", WorkerCommands.dockerCpus("2"));
        assertEquals("512m", WorkerCommands.dockerMemory("512Mi"));
        assertEquals("2g", WorkerCommands.dockerMemory("2Gi"));
        assertEquals("1024", WorkerCommands.dockerMemory("1024"));
    }

    @Test
    void cleanupCommandsUseTheRunLabel() {
        WorkerSpec s = docker(null, false);
        assertEquals(List.of("docker", "ps", "-aq", "--filter", "label=gatf.io/run=20261116-100100-abc123"), WorkerCommands.dockerListByRun(s));
        assertEquals(List.of("docker", "rm", "-f", "-v", "a", "b"), WorkerCommands.dockerRemove(s, List.of("a", "b")));
        WorkerSpec k = k8s(false);
        assertEquals(List.of("kubectl", "--context", "kind-kind", "-n", "load", "delete", "job,pod,secret", "-l",
                "gatf.io/run=20261116-100100-abc123", "--ignore-not-found", "--wait=false"), WorkerCommands.kubectlDeleteByRun(k));
        assertEquals(List.of("kubectl", "--context", "kind-kind", "-n", "load", "delete", "job/gatf-workers-20261116-100100-abc123",
                "secret/gatf-workers-20261116-100100-abc123", "--ignore-not-found", "--wait=false"), WorkerCommands.kubectlDeleteByName(k));
    }

    @Test
    void kubectlSecretComesFromFilesOnly() {
        List<String> a = WorkerCommands.kubectlCreateSecret(k8s(true), "/tmp/d/secret", "/tmp/d/keystore", "/tmp/d/keystore-pass");
        String s = String.join(" ", a);
        assertTrue(s.contains("create secret generic gatf-workers-20261116-100100-abc123 --from-file=secret=/tmp/d/secret"), s);
        assertTrue(s.contains("--from-file=keystore=/tmp/d/keystore --from-file=keystore-pass=/tmp/d/keystore-pass"), s);
        assertFalse(s.contains("--from-literal"), s);
        assertEquals(List.of("kubectl", "--context", "kind-kind", "-n", "load", "apply", "-f", "-"), WorkerCommands.kubectlApplyStdin(k8s(false)));
    }

    @Test
    void jobManifestIsAValidJobWithTheSecretOnlyAsAVolume() throws Exception {
        String json = WorkerCommands.k8sJobManifest(k8s(true));
        JsonNode job = new ObjectMapper().readTree(json);
        assertEquals("batch/v1", job.path("apiVersion").asText());
        assertEquals("Job", job.path("kind").asText());
        assertEquals("gatf-workers-20261116-100100-abc123", job.path("metadata").path("name").asText());
        assertEquals("load", job.path("metadata").path("namespace").asText());
        assertEquals("20261116-100100-abc123", job.path("metadata").path("labels").path("gatf.io/run").asText());
        JsonNode spec = job.path("spec");
        assertEquals(4, spec.path("parallelism").asInt());
        assertEquals(4, spec.path("completions").asInt());
        assertEquals(0, spec.path("backoffLimit").asInt());
        assertEquals(3600, spec.path("activeDeadlineSeconds").asInt());
        JsonNode tpl = spec.path("template");
        assertEquals("20261116-100100-abc123", tpl.path("metadata").path("labels").path("gatf.io/run").asText(),
                "pods carry the run label for the readiness query and the label sweep");
        JsonNode pod = tpl.path("spec");
        assertEquals("Never", pod.path("restartPolicy").asText());
        assertFalse(pod.path("automountServiceAccountToken").asBoolean(true));
        JsonNode c = pod.path("containers").get(0);
        assertEquals("ghcr.io/acme/gatf-worker:5.0.1", c.path("image").asText());
        assertEquals("java", c.path("command").get(0).asText());
        assertTrue(c.path("env").isMissingNode() && c.path("envFrom").isMissingNode(), "no environment variables: the secret is a file");
        assertEquals(9567, c.path("ports").get(0).path("containerPort").asInt());
        assertTrue(c.path("readinessProbe").path("exec").path("command").get(2).asText().contains(WorkerSpec.READY_MARKER));
        assertEquals("/run/secrets/gatf", c.path("volumeMounts").get(0).path("mountPath").asText());
        assertTrue(c.path("volumeMounts").get(0).path("readOnly").asBoolean());
        assertEquals("2", c.path("resources").path("limits").path("cpu").asText());
        assertEquals("2Gi", c.path("resources").path("limits").path("memory").asText());
        assertFalse(c.path("securityContext").path("allowPrivilegeEscalation").asBoolean(true));
        JsonNode vol = pod.path("volumes").get(0);
        assertEquals("gatf-workers-20261116-100100-abc123", vol.path("secret").path("secretName").asText());
        assertEquals(0444, vol.path("secret").path("defaultMode").asInt());
        assertFalse(json.contains("\"data\"") || json.contains("\"stringData\""), "the manifest carries no Secret data");
        // the k8s object names fit the 63-char label limit
        assertTrue(job.path("metadata").path("name").asText().length() <= 63);
    }

    @Test
    void readyPodsAndFailedPods() {
        WorkerSpec s = k8s(false);
        String out = "10.244.0.5 True Running\n10.244.0.6 False Running\n 10.244.0.7 True Running\n\n";
        assertEquals(List.of("10.244.0.5@9567", "10.244.0.7@9567"), WorkerCommands.readyPodNodes(s, out));
        assertEquals(List.of("[fd00::5]@9567"), WorkerCommands.readyPodNodes(s, "fd00::5 True Running"));
        assertEquals(List.of(), WorkerCommands.readyPodNodes(s, " Pending\n"));   // no IP yet
        assertTrue(WorkerCommands.anyPodFailed("10.0.0.1 False Failed\n"));
        assertFalse(WorkerCommands.anyPodFailed(out));
    }

    @Test
    void manifestMapIsPureData() {
        Map<String, Object> job = WorkerCommands.k8sJob(k8s(false));
        assertEquals("Job", job.get("kind"));
    }
}
