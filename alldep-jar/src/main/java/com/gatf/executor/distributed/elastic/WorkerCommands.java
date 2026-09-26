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

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

/**
 * Δ196: pure builders for the worker command line, the docker/kubectl argument lists and the Kubernetes Job manifest.
 * Nothing here runs a process. No secret value ever appears in an output: workers get the shared secret (and a TLS
 * keystore password) only as files under {@link WorkerSpec#SECRET_DIR}.
 */
public final class WorkerCommands {

    private WorkerCommands() {}

    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);

    /** The process each worker runs: the GATF listener, reading the secret (and TLS keystore) from the secret mount. */
    public static List<String> workerJavaArgv(WorkerSpec s) {
        List<String> a = new ArrayList<>();
        a.add("java");
        a.add("-XX:MaxRAMPercentage=75");
        a.add("-Dgatf.console.level=info");
        a.add("-Dgatf.log.dir=" + WorkerSpec.WORKER_LOG_DIR);
        a.add("-Dgatf.dist.secretFile=" + WorkerSpec.SECRET_DIR + "/" + WorkerSpec.SECRET_FILE);
        if (s.tls()) {
            a.add("-Dgatf.dist.tls=true");
            a.add("-Dgatf.dist.keyStore=" + WorkerSpec.SECRET_DIR + "/" + WorkerSpec.KEYSTORE_FILE);
            a.add("-Dgatf.dist.keyStoreType=" + s.tlsKeyStoreType());
            a.add("-Dgatf.dist.keyStorePasswordFile=" + WorkerSpec.SECRET_DIR + "/" + WorkerSpec.KEYSTORE_PASS_FILE);
        }
        a.add("-jar");
        a.add(s.imageJarPath());
        a.add("-listener");
        a.add(String.valueOf(s.port()));
        a.add("/tmp");
        return a;
    }

    // ---------------------------------------------------------------- docker

    /** {@code docker run -d ...} for worker {@code i}; {@code secretDir} is the host dir mounted read-only at the secret mount. */
    public static List<String> dockerRun(WorkerSpec s, int i, String secretDir) {
        if (secretDir.indexOf(',') >= 0) throw new IllegalArgumentException("secret dir path must not contain ','");
        List<String> a = new ArrayList<>();
        a.add(s.binary());
        a.add("run");
        a.add("-d");
        a.add("--name");
        a.add(s.containerName(i));
        a.add("--label");
        a.add(WorkerSpec.LABEL_ELASTIC + "=true");
        a.add("--label");
        a.add(s.runSelector());
        if (s.network() != null) {
            a.add("--network");
            a.add(s.network());
        } else {
            a.add("-p");
            a.add(s.publishHost() + "::" + s.port());
        }
        if (s.cpu() != null) {
            a.add("--cpus");
            a.add(dockerCpus(s.cpu()));
        }
        if (s.memory() != null) {
            a.add("--memory");
            a.add(dockerMemory(s.memory()));
        }
        a.add("--security-opt");
        a.add("no-new-privileges");
        a.add("--mount");
        a.add("type=bind,src=" + secretDir + ",dst=" + WorkerSpec.SECRET_DIR + ",readonly");
        if (s.jarHostPath() != null) {
            a.add("--mount");
            a.add("type=bind,src=" + s.jarHostPath() + ",dst=" + s.imageJarPath() + ",readonly");
        }
        a.add("-w");
        a.add("/tmp");
        List<String> java = workerJavaArgv(s);
        a.add("--entrypoint");
        a.add(java.get(0));
        a.add(s.image());
        a.addAll(java.subList(1, java.size()));
        return a;
    }

    /** {@code docker port <name> <port>/tcp}: prints the published host address. */
    public static List<String> dockerPort(WorkerSpec s, int i) {
        return List.of(s.binary(), "port", s.containerName(i), s.port() + "/tcp");
    }

    public static List<String> dockerLogs(WorkerSpec s, int i) {
        return List.of(s.binary(), "logs", "--tail", "200", s.containerName(i));
    }

    public static List<String> dockerRunning(WorkerSpec s, int i) {
        return List.of(s.binary(), "inspect", "-f", "{{.State.Running}}", s.containerName(i));
    }

    /** Remove the named containers (and their anonymous volumes), running or not. */
    public static List<String> dockerRemove(WorkerSpec s, Collection<String> names) {
        List<String> a = new ArrayList<>(List.of(s.binary(), "rm", "-f", "-v"));
        a.addAll(names);
        return a;
    }

    /** Label sweep: ids of every container of this run, whatever its state. */
    public static List<String> dockerListByRun(WorkerSpec s) {
        return List.of(s.binary(), "ps", "-aq", "--filter", "label=" + s.runSelector());
    }

    /**
     * The coordinator's address for worker {@code i}: the container name on a user network, else the published port
     * from {@code docker port} output (first line, e.g. {@code 127.0.0.1:49153} or {@code [::1]:49153}).
     *
     * @return a {@code host@port} node string, as {@code distributedNodes} takes it
     */
    public static String dockerNode(WorkerSpec s, int i, String dockerPortOutput) {
        if (s.network() != null) {
            return s.containerName(i) + "@" + s.port();
        }
        if (dockerPortOutput == null) throw new IllegalStateException("no published port for " + s.containerName(i));
        for (String line : dockerPortOutput.split("\\R")) {
            String l = line.trim();
            int c = l.lastIndexOf(':');
            if (c <= 0 || c == l.length() - 1) continue;
            String host = l.substring(0, c);
            String port = l.substring(c + 1);
            if (port.isEmpty() || port.length() > 5 || !port.chars().allMatch(Character::isDigit)) continue;
            int p = Integer.parseInt(port);
            if (p < 1 || p > 65535) continue;
            if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            if (host.equals("0.0.0.0") || host.equals("::")) {
                // a wildcard answer: connect where it was published (loopback when that is a wildcard too)
                String ph = s.publishHost();
                host = ph == null || ph.equals("0.0.0.0") || ph.equals("::") || ph.equals("[::]") ? "127.0.0.1" : ph;
                if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
            }
            return host + "@" + p;
        }
        throw new IllegalStateException("cannot parse the published port of " + s.containerName(i) + ": " + dockerPortOutput.trim());
    }

    /** Kubernetes cpu (e.g. {@code 500m}) to docker {@code --cpus} cores. */
    static String dockerCpus(String cpu) {
        if (cpu.endsWith("m")) {
            return new BigDecimal(cpu.substring(0, cpu.length() - 1)).movePointLeft(3).stripTrailingZeros().toPlainString();
        }
        return cpu;
    }

    /** Kubernetes memory (e.g. {@code 512Mi}, {@code 2Gi}, {@code 1G}) to a docker {@code --memory} value (k, m, g; binary units). */
    static String dockerMemory(String mem) {
        String m = mem;
        if (m.endsWith("i")) m = m.substring(0, m.length() - 1);
        return m.toLowerCase(java.util.Locale.ROOT);
    }

    // ---------------------------------------------------------------- kubernetes

    private static List<String> kubectl(WorkerSpec s) {
        List<String> a = new ArrayList<>();
        a.add(s.binary());
        if (s.kubeContext() != null) {
            a.add("--context");
            a.add(s.kubeContext());
        }
        a.add("-n");
        a.add(s.namespace());
        return a;
    }

    /**
     * {@code kubectl create secret generic} from files only (never {@code --from-literal}), so the value is not on any
     * command line. {@code keystore} / {@code keystorePass} are null without TLS.
     */
    public static List<String> kubectlCreateSecret(WorkerSpec s, String secretFile, String keystore, String keystorePass) {
        List<String> a = kubectl(s);
        a.addAll(List.of("create", "secret", "generic", s.k8sName(), "--from-file=" + WorkerSpec.SECRET_FILE + "=" + secretFile));
        if (keystore != null) a.add("--from-file=" + WorkerSpec.KEYSTORE_FILE + "=" + keystore);
        if (keystorePass != null) a.add("--from-file=" + WorkerSpec.KEYSTORE_PASS_FILE + "=" + keystorePass);
        return a;
    }

    public static List<String> kubectlLabelSecret(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("label", "secret", s.k8sName(), WorkerSpec.LABEL_ELASTIC + "=true", s.runSelector()));
        return a;
    }

    /** {@code kubectl apply -f -}: the Job manifest goes on stdin. */
    public static List<String> kubectlApplyStdin(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("apply", "-f", "-"));
        return a;
    }

    /** One line per pod: {@code <podIP> <Ready status> <phase>}. */
    public static List<String> kubectlPods(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("get", "pods", "-l", s.runSelector(), "-o",
                "jsonpath={range .items[*]}{.status.podIP}{\" \"}{.status.conditions[?(@.type==\"Ready\")].status}{\" \"}{.status.phase}{\"\\n\"}{end}"));
        return a;
    }

    public static List<String> kubectlLogs(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("logs", "-l", s.runSelector(), "--tail", "20", "--prefix"));
        return a;
    }

    public static List<String> kubectlDeleteByName(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("delete", "job/" + s.k8sName(), "secret/" + s.k8sName(), "--ignore-not-found", "--wait=false"));
        return a;
    }

    /** Label sweep: anything of this run that survived (a Job's pods, a Secret whose label step failed is gone by name). */
    public static List<String> kubectlDeleteByRun(WorkerSpec s) {
        List<String> a = kubectl(s);
        a.addAll(List.of("delete", "job,pod,secret", "-l", s.runSelector(), "--ignore-not-found", "--wait=false"));
        return a;
    }

    /** Ready pod addresses from {@link #kubectlPods} output, as {@code ip@port} node strings. */
    public static List<String> readyPodNodes(WorkerSpec s, String podsOutput) {
        List<String> nodes = new ArrayList<>();
        if (podsOutput == null) return nodes;
        for (String line : podsOutput.split("\\R")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 2 && !f[0].isEmpty() && "True".equals(f[1])) {
                String ip = f[0];
                nodes.add((ip.indexOf(':') >= 0 ? "[" + ip + "]" : ip) + "@" + s.port());
            }
        }
        return nodes;
    }

    /** True when some pod of the run has failed (it will never become ready: stop waiting). */
    public static boolean anyPodFailed(String podsOutput) {
        if (podsOutput == null) return false;
        for (String line : podsOutput.split("\\R")) {
            String[] f = line.trim().split("\\s+");
            if (f.length >= 1 && "Failed".equals(f[f.length - 1])) return true;
        }
        return false;
    }

    /** The Job manifest object (pure data, no secret), rendered by {@link #k8sJobManifest}. */
    public static Map<String, Object> k8sJob(WorkerSpec s) {
        Map<String, Object> labels = new LinkedHashMap<>();
        labels.put("app.kubernetes.io/name", "gatf-worker");
        labels.put(WorkerSpec.LABEL_ELASTIC, "true");
        labels.put(WorkerSpec.LABEL_RUN, s.runId());

        Map<String, Object> container = new LinkedHashMap<>();
        container.put("name", "gatf-worker");
        container.put("image", s.image());
        container.put("imagePullPolicy", "IfNotPresent");
        container.put("command", workerJavaArgv(s));
        container.put("ports", List.of(map("name", "gatf-dist", "containerPort", s.port(), "protocol", "TCP")));
        // readiness from the listener's own log line: a TCP probe would open a connection the node logs as a rejected handshake
        container.put("readinessProbe", map(
                "exec", map("command", List.of("sh", "-c", "grep -qs '" + WorkerSpec.READY_MARKER + "' " + WorkerSpec.WORKER_LOG_DIR + "/gatf.log")),
                "initialDelaySeconds", 2, "periodSeconds", 2, "failureThreshold", 3));
        container.put("volumeMounts", List.of(map("name", "gatf-dist-secret", "mountPath", WorkerSpec.SECRET_DIR, "readOnly", true)));
        if (s.cpu() != null || s.memory() != null) {
            Map<String, Object> lim = new LinkedHashMap<>();
            if (s.cpu() != null) lim.put("cpu", s.cpu());
            if (s.memory() != null) lim.put("memory", s.memory());
            container.put("resources", map("requests", lim, "limits", lim));
        }
        container.put("securityContext", map("allowPrivilegeEscalation", false));

        Map<String, Object> podSpec = new LinkedHashMap<>();
        podSpec.put("restartPolicy", "Never");
        podSpec.put("automountServiceAccountToken", false);
        podSpec.put("containers", List.of(container));
        podSpec.put("volumes", List.of(map("name", "gatf-dist-secret", "secret", map("secretName", s.k8sName(), "defaultMode", 0444))));

        Map<String, Object> jobSpec = new LinkedHashMap<>();
        jobSpec.put("parallelism", s.count());
        jobSpec.put("completions", s.count());
        jobSpec.put("backoffLimit", 0);
        jobSpec.put("activeDeadlineSeconds", s.maxLifetimeSeconds());
        jobSpec.put("ttlSecondsAfterFinished", 300);
        jobSpec.put("template", map("metadata", map("labels", labels), "spec", podSpec));

        Map<String, Object> job = new LinkedHashMap<>();
        job.put("apiVersion", "batch/v1");
        job.put("kind", "Job");
        job.put("metadata", map("name", s.k8sName(), "namespace", s.namespace(), "labels", labels));
        job.put("spec", jobSpec);
        return job;
    }

    /** The Job manifest as JSON (kubectl accepts JSON manifests). */
    public static String k8sJobManifest(WorkerSpec s) {
        try {
            return JSON.writeValueAsString(k8sJob(s));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) m.put((String) kv[i], kv[i + 1]);
        return m;
    }
}
