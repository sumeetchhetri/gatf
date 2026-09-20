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

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Δ196: workers as one Kubernetes Job ({@code parallelism = completions = count}). The shared secret (and TLS keystore)
 * goes into a Secret created from files with {@code kubectl create secret generic --from-file}, mounted read-only;
 * the Job manifest goes to {@code kubectl apply -f -} on stdin and holds no secret. Ready = the pod's readiness probe
 * (the listener's log line). The coordinator reaches the pods by pod IP, so it must run in the cluster (or on a
 * network that routes pod IPs).
 */
final class KubernetesWorkers extends WorkerBackend {

    private volatile boolean created;

    KubernetesWorkers(WorkerSpec spec, ProcessRunner runner, ElasticRedactor redactor, Consumer<String> log, LongSupplier clock, Sleeper sleeper) {
        super(spec, runner, redactor, log, clock, sleeper);
    }

    @Override
    public List<String> start(Path secretDir) throws InterruptedException {
        Path ks = secretDir.resolve(WorkerSpec.KEYSTORE_FILE);
        Path ksPass = secretDir.resolve(WorkerSpec.KEYSTORE_PASS_FILE);
        List<String> secret = WorkerCommands.kubectlCreateSecret(spec, secretDir.resolve(WorkerSpec.SECRET_FILE).toString(),
                Files.exists(ks) ? ks.toString() : null, Files.exists(ksPass) ? ksPass.toString() : null);
        stopIfAborted();
        created = true;
        log.accept("Elastic workers: " + redactor.redact(secret));
        ProcessRunner.Result r = cli(secret, null, CLI_TIMEOUT_MS);
        if (!r.ok()) throw new IllegalStateException(fail("cannot create the worker Secret " + spec.k8sName(), secret, r));
        List<String> label = WorkerCommands.kubectlLabelSecret(spec);
        r = cli(label, null, CLI_TIMEOUT_MS);
        if (!r.ok()) log.accept(fail("Elastic workers: labelling the Secret failed (it is still removed by name)", label, r));

        List<String> apply = WorkerCommands.kubectlApplyStdin(spec);
        log.accept("Elastic workers: " + redactor.redact(apply) + " (Job " + spec.k8sName() + ", " + spec.count() + " pods)");
        stopIfAborted();
        r = cli(apply, WorkerCommands.k8sJobManifest(spec).getBytes(StandardCharsets.UTF_8), CLI_TIMEOUT_MS);
        stopIfAborted();
        if (!r.ok()) throw new IllegalStateException(fail("cannot create the worker Job " + spec.k8sName(), apply, r));

        long deadline = clock.getAsLong() + spec.readyTimeoutSeconds() * 1000L;
        List<String> pods = WorkerCommands.kubectlPods(spec);
        int seen = 0;
        while (true) {
            stopIfAborted();
            r = cli(pods, null, CLI_TIMEOUT_MS);
            if (r.ok()) {
                List<String> nodes = WorkerCommands.readyPodNodes(spec, r.output());
                seen = nodes.size();
                if (nodes.size() >= spec.count()) return nodes.subList(0, spec.count());
                if (WorkerCommands.anyPodFailed(r.output())) {
                    throw new IllegalStateException("a worker pod failed before it was ready" + podLogs());
                }
            }
            if (clock.getAsLong() >= deadline) {
                throw new IllegalStateException("workers not ready after " + spec.readyTimeoutSeconds() + "s: " + seen + " of " + spec.count()
                        + " ready" + podLogs());
            }
            sleeper.sleep(POLL_MS);
        }
    }

    private String podLogs() {
        ProcessRunner.Result l = cli(WorkerCommands.kubectlLogs(spec), null, CLI_TIMEOUT_MS);
        return l.ok() && !l.output().isBlank() ? redactor.redact("; last log lines: " + tail(l.output(), 800)) : "";
    }

    @Override
    public boolean teardown() {
        if (!created) return true;   // nothing was asked of the cluster yet
        boolean clean = true;
        List<String> byName = WorkerCommands.kubectlDeleteByName(spec);
        ProcessRunner.Result r = cli(byName, null, CLI_TIMEOUT_MS);
        if (!r.ok()) {
            log.accept(fail("Elastic workers: deleting the Job / Secret failed", byName, r));
            clean = false;
        }
        List<String> byRun = WorkerCommands.kubectlDeleteByRun(spec);
        r = cli(byRun, null, CLI_TIMEOUT_MS);
        if (!r.ok()) {
            log.accept(fail("Elastic workers: label sweep failed; clean up with: kubectl -n " + spec.namespace() + " delete job,pod,secret -l "
                    + spec.runSelector(), byRun, r));
            clean = false;
        }
        created = false;
        return clean;
    }
}
