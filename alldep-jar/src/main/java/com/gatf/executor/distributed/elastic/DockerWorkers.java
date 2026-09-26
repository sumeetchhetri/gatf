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

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/**
 * Δ196: workers as Docker containers ({@code docker run -d}), one per worker, labelled with the run id. Ready = the
 * listener's "listening" line is in the container log. A container that exits before that fails the start at once.
 */
final class DockerWorkers extends WorkerBackend {

    /** Every container name this run asked docker to create (removed by name in teardown even if run failed). */
    private final Set<String> created = Collections.synchronizedSet(new LinkedHashSet<>());

    DockerWorkers(WorkerSpec spec, ProcessRunner runner, ElasticRedactor redactor, Consumer<String> log, LongSupplier clock, Sleeper sleeper) {
        super(spec, runner, redactor, log, clock, sleeper);
    }

    @Override
    public List<String> start(Path secretDir) throws InterruptedException {
        for (int i = 0; i < spec.count(); i++) {
            stopIfAborted();
            List<String> argv = WorkerCommands.dockerRun(spec, i, secretDir.toString());
            created.add(spec.containerName(i));
            log.accept("Elastic workers: " + redactor.redact(argv));
            ProcessRunner.Result r = cli(argv, null, START_TIMEOUT_MS);
            stopIfAborted();   // closed while this docker run was in flight: its container is removed too
            if (!r.ok()) {
                throw new IllegalStateException(fail("cannot start worker " + spec.containerName(i), argv, r));
            }
        }

        long deadline = clock.getAsLong() + spec.readyTimeoutSeconds() * 1000L;
        Set<Integer> pending = new TreeSet<>();
        for (int i = 0; i < spec.count(); i++) pending.add(i);
        while (true) {
            stopIfAborted();
            for (Integer i : new ArrayList<>(pending)) {
                ProcessRunner.Result logs = cli(WorkerCommands.dockerLogs(spec, i), null, CLI_TIMEOUT_MS);
                if (logs.ok() && logs.output() != null && logs.output().contains(WorkerSpec.READY_MARKER)) {
                    pending.remove(i);
                    continue;
                }
                ProcessRunner.Result running = cli(WorkerCommands.dockerRunning(spec, i), null, CLI_TIMEOUT_MS);
                if (running.ok() && "false".equals(running.output().trim())) {
                    throw new IllegalStateException(redactor.redact("worker " + spec.containerName(i) + " exited before it was ready: "
                            + tail(logs.output(), 800)));
                }
            }
            if (pending.isEmpty()) break;
            if (clock.getAsLong() >= deadline) {
                throw new IllegalStateException("workers not ready after " + spec.readyTimeoutSeconds() + "s: " + pending.size() + " of "
                        + spec.count() + " (" + spec.containerName(pending.iterator().next()) + " ...)");
            }
            sleeper.sleep(POLL_MS);
        }

        List<String> nodes = new ArrayList<>();
        for (int i = 0; i < spec.count(); i++) {
            String portOut = null;
            if (spec.network() == null) {
                List<String> argv = WorkerCommands.dockerPort(spec, i);
                ProcessRunner.Result r = cli(argv, null, CLI_TIMEOUT_MS);
                if (!r.ok()) throw new IllegalStateException(fail("cannot read the published port of " + spec.containerName(i), argv, r));
                portOut = r.output();
            }
            nodes.add(WorkerCommands.dockerNode(spec, i, portOut));
        }
        return nodes;
    }

    @Override
    public boolean teardown() {
        boolean clean = true;
        List<String> names;
        synchronized (created) {
            names = new ArrayList<>(created);
        }
        if (!names.isEmpty()) {
            List<String> argv = WorkerCommands.dockerRemove(spec, names);
            ProcessRunner.Result r = cli(argv, null, CLI_TIMEOUT_MS);
            if (!r.ok() && !r.output().contains("No such container")) {
                log.accept(fail("Elastic workers: removing by name failed", argv, r));
                clean = false;
            }
        }
        // label sweep: catches a container whose name step went wrong, or one started by a half-finished docker run
        List<String> list = WorkerCommands.dockerListByRun(spec);
        ProcessRunner.Result ids = cli(list, null, CLI_TIMEOUT_MS);
        if (!ids.ok()) {
            log.accept(fail("Elastic workers: label sweep failed", list, ids));
            return false;
        }
        List<String> left = new ArrayList<>();
        for (String id : ids.output().split("\\s+")) {
            if (id.matches("[0-9a-fA-F]{6,64}")) left.add(id);
        }
        if (!left.isEmpty()) {
            List<String> argv = WorkerCommands.dockerRemove(spec, left);
            ProcessRunner.Result r = cli(argv, null, CLI_TIMEOUT_MS);
            if (!r.ok()) {
                log.accept(fail("Elastic workers: label sweep removal failed; remove them with: docker rm -f $(docker ps -aq --filter label="
                        + spec.runSelector() + ")", argv, r));
                clean = false;
            }
        }
        created.removeAll(names);
        return clean;
    }
}
