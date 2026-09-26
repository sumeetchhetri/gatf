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

/**
 * Δ196: a validated, fully defaulted {@link ElasticWorkersConfig} for one run (built by {@link ElasticWorkerPlan#resolve}).
 * Holds no secret: only where the secret files are mounted.
 *
 * @param runId       DNS-safe id of this run; every container / Job / Secret carries it as the {@code gatf.io/run} label
 * @param jarHostPath Docker only: host jar mounted at {@link #imageJarPath}, or null when the image holds the jar
 * @param tls         the coordinator speaks TLS, so the workers serve TLS with the mounted keystore
 * @param tlsKeyStoreHostPath coordinator-side keystore copied into the secret mount (null without TLS)
 */
public record WorkerSpec(String runId, Mode mode, int count, String image, String jarHostPath, String imageJarPath, int port,
        String network, String publishHost, String namespace, String kubeContext, String cpu, String memory, int readyTimeoutSeconds,
        int maxLifetimeSeconds, boolean tls, String tlsKeyStoreHostPath, String tlsKeyStoreType, String tlsKeyStorePasswordEnv,
        String binary) {

    public enum Mode { DOCKER, KUBERNETES }

    /** Directory the secret files are mounted at inside every worker. */
    public static final String SECRET_DIR = "/run/secrets/gatf";
    public static final String SECRET_FILE = "secret";
    public static final String KEYSTORE_FILE = "keystore";
    public static final String KEYSTORE_PASS_FILE = "keystore-pass";

    public static final String LABEL_ELASTIC = "gatf.io/elastic";
    public static final String LABEL_RUN = "gatf.io/run";

    /** Printed by a worker's listener once it accepts connections (DistributedGatfListener); the readiness marker. */
    public static final String READY_MARKER = "node listening on port";

    /** Worker-side log directory (also what the Kubernetes readiness probe greps). */
    public static final String WORKER_LOG_DIR = "/tmp/gatf-logs";

    /** Docker container name of worker {@code i} (0-based). */
    public String containerName(int i) {
        return "gatf-worker-" + runId + "-" + i;
    }

    /** Kubernetes Job and Secret name. */
    public String k8sName() {
        return "gatf-workers-" + runId;
    }

    /** {@code key=value} run label, for docker filters and kubectl selectors. */
    public String runSelector() {
        return LABEL_RUN + "=" + runId;
    }
}
