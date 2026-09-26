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
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** Δ196: starts a run's workers and removes them again (Docker containers or a Kubernetes Job). */
public abstract class WorkerBackend {

    /** Pause between readiness polls. */
    public interface Sleeper {
        void sleep(long ms) throws InterruptedException;
    }

    static final long CLI_TIMEOUT_MS = 60_000;
    static final long START_TIMEOUT_MS = 600_000;   // docker run may pull the image first
    static final long POLL_MS = 1000;

    protected final WorkerSpec spec;
    protected final ProcessRunner runner;
    protected final ElasticRedactor redactor;
    protected final Consumer<String> log;
    protected final LongSupplier clock;
    protected final Sleeper sleeper;

    /** Set by {@link #abort} (session close, possibly from the shutdown hook) while {@link #start} may still run. */
    protected volatile boolean aborted;

    protected WorkerBackend(WorkerSpec spec, ProcessRunner runner, ElasticRedactor redactor, Consumer<String> log, LongSupplier clock, Sleeper sleeper) {
        this.spec = spec;
        this.runner = runner;
        this.redactor = redactor;
        this.log = log;
        this.clock = clock;
        this.sleeper = sleeper;
    }

    /**
     * Start every worker and wait until all are ready.
     *
     * @param secretDir host dir holding the secret files ({@link WorkerSpec#SECRET_FILE} etc.)
     * @return the workers' {@code host@port} node strings, one per worker
     * @throws IllegalStateException when a worker fails to start or is not ready in time (the caller tears down)
     */
    public abstract List<String> start(Path secretDir) throws InterruptedException;

    /**
     * Remove everything this run started, by name and then by the run label. Never throws.
     *
     * @return true when every removal command succeeded
     */
    public abstract boolean teardown();

    /**
     * Stop a {@link #start} running on another thread: it tears down what it created at its next step and throws.
     * The CLI call in flight finishes first (a {@code docker run} is not killed half-way, so its container is known).
     */
    public void abort() {
        aborted = true;
    }

    /** In start(): when aborted, remove what this run created and stop. */
    protected void stopIfAborted() {
        if (aborted) {
            teardown();
            throw new IllegalStateException("aborted: the run is shutting down");
        }
    }

    /** Run one CLI command, logging a failure (redacted). */
    protected ProcessRunner.Result cli(List<String> argv, byte[] stdin, long timeoutMs) {
        ProcessRunner.Result r;
        try {
            r = runner.run(argv, stdin, timeoutMs);
        } catch (RuntimeException e) {
            r = new ProcessRunner.Result(-1, String.valueOf(e.getMessage()));
        }
        if (r == null) r = new ProcessRunner.Result(-1, "");
        return r;
    }

    protected String fail(String what, List<String> argv, ProcessRunner.Result r) {
        return redactor.redact(what + " (" + argv.get(0) + " " + (argv.size() > 1 ? argv.get(1) : "") + " exited " + r.code() + "): "
                + tail(r.output(), 800));
    }

    static String tail(String s, int max) {
        if (s == null) return "";
        String t = s.trim();
        return t.length() <= max ? t : "..." + t.substring(t.length() - max);
    }

    static WorkerBackend of(WorkerSpec spec, ProcessRunner runner, ElasticRedactor redactor, Consumer<String> log, LongSupplier clock, Sleeper sleeper) {
        return spec.mode() == WorkerSpec.Mode.DOCKER
                ? new DockerWorkers(spec, runner, redactor, log, clock, sleeper)
                : new KubernetesWorkers(spec, runner, redactor, log, clock, sleeper);
    }
}
