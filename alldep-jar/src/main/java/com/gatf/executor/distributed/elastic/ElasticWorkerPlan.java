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

import java.io.File;
import java.security.SecureRandom;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.Locale;
import java.util.regex.Pattern;

import com.gatf.executor.distributed.elastic.WorkerSpec.Mode;

/**
 * Δ196: pure planning for elastic workers: whether a run launches them, and the validated {@link WorkerSpec}. Every
 * value that ends up in a docker/kubectl argument list is checked against a strict pattern here, so a config value can
 * never become an extra CLI flag (no value may start with {@code -}) or break out of a manifest field.
 */
public final class ElasticWorkerPlan {

    private ElasticWorkerPlan() {}

    public static final String DEFAULT_DOCKER_IMAGE = "eclipse-temurin:21-jre";
    public static final String DEFAULT_IMAGE_JAR = "/opt/gatf/gatf.jar";
    public static final int DEFAULT_PORT = 9567;
    public static final int MAX_COUNT = 256;

    static final Pattern IMAGE = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._/:@-]{0,254}");
    static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");
    static final Pattern DNS_LABEL = Pattern.compile("[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?");
    static final Pattern HOST = Pattern.compile("[A-Za-z0-9][A-Za-z0-9.:-]{0,253}|\\[[0-9A-Fa-f:.]+\\]");
    static final Pattern CPU = Pattern.compile("[0-9]+(\\.[0-9]+)?m?");
    /** Kubernetes quantities Docker can take too; a lowercase {@code m} (milli in Kubernetes, MB in Docker) is refused. */
    static final Pattern MEMORY = Pattern.compile("[0-9]+(Ki|Mi|Gi|k|M|G)?");
    /** kubectl context names: EKS ARNs, {@code user@cluster} and the like. */
    static final Pattern KUBE_CONTEXT = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._@:/-]{0,252}");
    /** The CLI must be a docker-compatible or kubectl-compatible tool (by file name), not any program. */
    static final Pattern DOCKER_CLI = Pattern.compile("(docker|podman|nerdctl)(\\.exe)?");
    static final Pattern KUBECTL_CLI = Pattern.compile("(kubectl|oc)(\\.exe)?");
    static final Pattern ABS_PATH = Pattern.compile("/[A-Za-z0-9._/-]{1,255}");
    static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_]{0,127}");
    static final Pattern KS_TYPE = Pattern.compile("[A-Za-z0-9]{1,16}");

    /**
     * True when this run distributes, so the {@code workers} block applies: load testing on and longer than 10s (the
     * executor's own gate), and for API runs more than one simulated user (an API run with one user never distributes).
     */
    public static boolean applies(ElasticWorkersConfig w, boolean loadTestingEnabled, Long loadTestingTime, boolean selenium,
            Integer concurrentUsers) {
        if (w == null || !loadTestingEnabled || loadTestingTime == null || loadTestingTime <= 10000) {
            return false;
        }
        return selenium || (concurrentUsers != null && concurrentUsers > 1);
    }

    /** A fresh run id: UTC time plus 6 random hex chars, lower case and DNS-label safe. */
    public static String newRunId(ZonedDateTime now, SecureRandom rnd) {
        byte[] b = new byte[3];
        rnd.nextBytes(b);
        return now.withZoneSameInstant(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")) + "-" + HexFormat.of().formatHex(b);
    }

    /**
     * Validate and default the config.
     *
     * @param tls     the coordinator runs with {@code -Dgatf.dist.tls=true}
     * @param ownJar  the jar the coordinator runs from (null when not run from a jar)
     * @throws IllegalArgumentException with a config-level message on any invalid value
     */
    public static WorkerSpec resolve(ElasticWorkersConfig w, String runId, boolean tls, String ownJar) {
        if (w == null) throw new IllegalArgumentException("workers: missing");
        if (runId == null || !DNS_LABEL.matcher(runId).matches()) throw new IllegalArgumentException("workers: invalid run id");
        String m = trim(w.getMode());
        Mode mode;
        if ("docker".equalsIgnoreCase(m)) {
            mode = Mode.DOCKER;
        } else if ("kubernetes".equalsIgnoreCase(m) || "k8s".equalsIgnoreCase(m)) {
            mode = Mode.KUBERNETES;
        } else {
            throw new IllegalArgumentException("workers.mode must be docker or kubernetes, was: " + (m == null ? "unset" : m));
        }
        Integer count = w.getCount();
        if (count == null || count < 1 || count > MAX_COUNT) {
            throw new IllegalArgumentException("workers.count must be 1.." + MAX_COUNT + ", was: " + count);
        }
        int port = w.getPort() == null ? DEFAULT_PORT : w.getPort();
        if (port < 1 || port > 65535) throw new IllegalArgumentException("workers.port must be 1..65535, was: " + port);

        String image = trim(w.getImage());
        String jar = trim(w.getJar());
        if (image != null) check(IMAGE, image, "workers.image");
        String imageJarPath = trim(w.getImageJarPath()) == null ? DEFAULT_IMAGE_JAR : trim(w.getImageJarPath());
        check(ABS_PATH, imageJarPath, "workers.imageJarPath");
        if (imageJarPath.contains("..")) throw new IllegalArgumentException("workers.imageJarPath must not contain ..");

        String jarHost = null;
        if (mode == Mode.DOCKER) {
            if (jar != null) {
                jarHost = jar;
            } else if (image == null) {
                if (ownJar == null) {
                    throw new IllegalArgumentException("workers: set workers.jar (or an image holding the GATF jar): the coordinator does not run from a jar");
                }
                jarHost = ownJar;
            }
            if (jarHost != null) {
                File jf = new File(jarHost).getAbsoluteFile();
                if (!jf.isFile()) throw new IllegalArgumentException("workers.jar is not a file: " + jarHost);
                jarHost = jf.getPath();
                if (jarHost.indexOf(',') >= 0 || jarHost.indexOf(':') >= 0 && !isWindowsDrive(jarHost)) {
                    throw new IllegalArgumentException("workers.jar path must not contain ',' or ':' (docker --mount syntax)");
                }
            }
            if (image == null) image = DEFAULT_DOCKER_IMAGE;
        } else {
            if (image == null) {
                throw new IllegalArgumentException("workers.image is required for kubernetes: an image holding the GATF jar at " + imageJarPath);
            }
            if (jar != null) throw new IllegalArgumentException("workers.jar applies to docker only; bake the jar into workers.image for kubernetes");
        }

        String network = trim(w.getNetwork());
        if (network != null) {
            if (mode != Mode.DOCKER) throw new IllegalArgumentException("workers.network applies to docker only");
            check(NAME, network, "workers.network");
        }
        String publishHost = trim(w.getPublishHost()) == null ? "127.0.0.1" : trim(w.getPublishHost());
        check(HOST, publishHost, "workers.publishHost");

        String namespace = trim(w.getNamespace()) == null ? "default" : trim(w.getNamespace());
        check(DNS_LABEL, namespace, "workers.namespace");
        String kubeContext = trim(w.getKubeContext());
        if (kubeContext != null) check(KUBE_CONTEXT, kubeContext, "workers.kubeContext");

        String cpu = trim(w.getCpu());
        if (cpu != null) check(CPU, cpu, "workers.cpu");
        String memory = trim(w.getMemory());
        if (memory != null) check(MEMORY, memory, "workers.memory");

        int ready = w.getReadyTimeoutSeconds() == null ? 120 : Math.max(5, Math.min(1800, w.getReadyTimeoutSeconds()));
        int life = w.getMaxLifetimeSeconds() == null ? 21600 : w.getMaxLifetimeSeconds();
        if (life < 60) throw new IllegalArgumentException("workers.maxLifetimeSeconds must be at least 60, was: " + life);

        String ks = trim(w.getTlsKeyStore());
        String ksType = trim(w.getTlsKeyStoreType()) == null ? "PKCS12" : trim(w.getTlsKeyStoreType());
        check(KS_TYPE, ksType, "workers.tlsKeyStoreType");
        String ksEnv = trim(w.getTlsKeyStorePasswordEnv());
        if (ksEnv != null) check(ENV_NAME, ksEnv, "workers.tlsKeyStorePasswordEnv");
        if (tls) {
            if (ks == null || ksEnv == null) {
                throw new IllegalArgumentException("workers: the coordinator runs with -Dgatf.dist.tls=true, so set workers.tlsKeyStore and workers.tlsKeyStorePasswordEnv for the workers' TLS listener");
            }
            File kf = new File(ks).getAbsoluteFile();
            if (!kf.isFile()) throw new IllegalArgumentException("workers.tlsKeyStore is not a file: " + ks);
            ks = kf.getPath();
        } else {
            ks = null;   // a keystore without TLS on the coordinator is not used
        }

        String binary = trim(mode == Mode.DOCKER ? w.getDockerBinary() : w.getKubectlBinary());
        if (binary == null) binary = mode == Mode.DOCKER ? "docker" : "kubectl";
        String base = new File(binary).getName();
        if (binary.startsWith("-") || !(mode == Mode.DOCKER ? DOCKER_CLI : KUBECTL_CLI).matcher(base).matches()) {
            throw new IllegalArgumentException("workers." + (mode == Mode.DOCKER ? "dockerBinary must be docker, podman or nerdctl"
                    : "kubectlBinary must be kubectl or oc") + " (a path to one is fine), was: " + binary);
        }

        return new WorkerSpec(runId, mode, count, image, jarHost, imageJarPath, port, network, publishHost, namespace, kubeContext,
                cpu, memory, ready, life, tls, ks, ksType, ksEnv, binary);
    }

    private static boolean isWindowsDrive(String p) {
        return p.length() > 2 && Character.isLetter(p.charAt(0)) && p.charAt(1) == ':' && p.indexOf(':', 2) < 0;
    }

    private static void check(Pattern p, String v, String what) {
        if (!p.matcher(v).matches()) {
            throw new IllegalArgumentException(what + " has an invalid value: " + v);
        }
    }

    private static String trim(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    /** {@code docker} / {@code kubernetes}, for log lines. */
    static String modeName(Mode m) {
        return m.name().toLowerCase(Locale.ROOT);
    }
}
