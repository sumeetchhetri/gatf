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
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.stream.Stream;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.distributed.DistributedTransport;

/**
 * Δ196: elastic load workers for one run. {@link #open} starts the run's workers (when the config has a {@code workers}
 * block and the run distributes), waits until they are ready and adds them to the config's distributed nodes for the
 * run; {@link #close} removes them (by name, then by the run label), deletes the secret files and restores the config.
 * close is idempotent and also runs from a JVM shutdown hook, so a killed coordinator still cleans up.
 *
 * Secret: the coordinator's configured {@code gatf.dist.secret} / {@code gatf.dist.secretFile}, else a fresh random
 * one for the duration of the run(s) (set on the coordinator through {@link DistributedTransport#setRunSecret}). The
 * workers get it only as a mounted file (Docker bind mount, Kubernetes Secret volume), never as an argument or
 * environment variable.
 */
public final class ElasticWorkerSession implements AutoCloseable {

    private static final Logger logger = LogManager.getLogger(ElasticWorkerSession.class.getSimpleName());

    /** Configs with a live session: a nested run of the same config (a selenium retry round) reuses its workers. */
    private static final Set<GatfExecutorConfig> ACTIVE = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));

    private static final Object SECRET_LOCK = new Object();
    private static String ephemeralSecret;
    private static int ephemeralRefs;

    /** What a session needs from the outside world; replaced in tests. */
    public record Deps(ProcessRunner runner, LongSupplier clock, WorkerBackend.Sleeper sleeper, Function<String, String> env,
            String ownJar, Path tmpBase, Consumer<String> log, boolean shutdownHook) {

        public static Deps system() {
            return new Deps(ProcessRunner.SYSTEM, System::currentTimeMillis, Thread::sleep, System::getenv, ElasticWorkerSession.ownJar(),
                    Path.of(System.getProperty("java.io.tmpdir")), logger::info, true);
        }
    }

    private final GatfExecutorConfig config;
    private final WorkerSpec spec;
    private final WorkerBackend backend;
    private final ElasticRedactor redactor;
    private final Deps deps;
    private final boolean usesEphemeral;
    private final AtomicBoolean closed = new AtomicBoolean();
    private volatile Path secretDir;
    private Thread hook;
    private volatile List<String> nodes = List.of();
    private boolean savedDistributed;
    private String[] savedNodes;
    private boolean configApplied;

    private ElasticWorkerSession(GatfExecutorConfig config, WorkerSpec spec, WorkerBackend backend, ElasticRedactor redactor, Deps deps,
            boolean usesEphemeral) {
        this.config = config;
        this.spec = spec;
        this.backend = backend;
        this.redactor = redactor;
        this.deps = deps;
        this.usesEphemeral = usesEphemeral;
    }

    /** {@link #open(GatfExecutorConfig, boolean, Deps)} with the real docker/kubectl CLI. */
    public static ElasticWorkerSession open(GatfExecutorConfig config, boolean selenium) throws Exception {
        if (config == null || config.getWorkers() == null) {
            return null;   // the common case: nothing to do, nothing touched
        }
        return open(config, selenium, Deps.system());
    }

    /**
     * Start this run's workers.
     *
     * @return the session (close it when the run ends), or null when the config has no {@code workers} block, the run
     *         does not distribute, or a session for this config is already open
     * @throws IllegalArgumentException on an invalid {@code workers} block
     * @throws IllegalStateException    when the workers cannot be started or are not ready in time (already torn down)
     */
    public static ElasticWorkerSession open(GatfExecutorConfig config, boolean selenium, Deps deps) throws Exception {
        ElasticWorkersConfig w = config == null ? null : config.getWorkers();
        if (w == null) return null;
        // the API path turns load testing off when compare mode has environments to compare
        boolean compareOnly = !selenium && config.isCompareEnabled() && config.getGatfTestDataConfig() != null
                && config.getGatfTestDataConfig().getCompareEnvBaseUrls() != null && !config.getGatfTestDataConfig().getCompareEnvBaseUrls().isEmpty();
        if (compareOnly || !ElasticWorkerPlan.applies(w, config.isLoadTestingEnabled(), config.getLoadTestingTime(), selenium,
                config.getConcurrentUserSimulationNum())) {
            deps.log().accept("Elastic workers: the workers block is ignored: this run does not distribute (it needs loadTestingEnabled, "
                    + "loadTestingTime > 10000" + (selenium ? "" : " and concurrentUserSimulationNum > 1") + ")");
            return null;
        }
        if (!ACTIVE.add(config)) {
            return null;
        }
        boolean registered = true;
        try {
            String configured = DistributedTransport.configuredSecret();
            boolean staticNodes = config.isDistributedLoadTests() && config.getDistributedNodes() != null && config.getDistributedNodes().length > 0;
            if (configured == null && staticNodes) {
                throw new IllegalArgumentException("workers: distributedNodes are set as well, so configure the shared secret they use "
                        + "(-Dgatf.dist.secret or -Dgatf.dist.secretFile): the elastic workers need one");
            }
            ElasticRedactor redactor = new ElasticRedactor();
            redactor.add(configured);

            WorkerSpec spec = ElasticWorkerPlan.resolve(w, ElasticWorkerPlan.newRunId(ZonedDateTime.now(), new SecureRandom()),
                    DistributedTransport.tls(), deps.ownJar());
            String ksPass = null;
            if (spec.tls()) {
                ksPass = deps.env().apply(spec.tlsKeyStorePasswordEnv());
                if (ksPass == null || ksPass.isEmpty()) {
                    throw new IllegalArgumentException("workers: environment variable " + spec.tlsKeyStorePasswordEnv() + " (tlsKeyStorePasswordEnv) is not set");
                }
                redactor.add(ksPass);
            } else {
                deps.log().accept("Elastic workers: the coordinator does not use TLS (-Dgatf.dist.tls), so the shared secret and test traffic "
                        + "cross the worker network in the clear");
            }

            String secret = configured;
            boolean ephemeral = false;
            if (secret == null) {
                secret = acquireEphemeral();
                ephemeral = true;
                redactor.add(secret);
            }
            ElasticWorkerSession s = new ElasticWorkerSession(config, spec,
                    WorkerBackend.of(spec, deps.runner(), redactor, deps.log(), deps.clock(), deps.sleeper()), redactor, deps, ephemeral);
            registered = false;   // from here close() owns ACTIVE and the ephemeral secret
            try {
                s.start(secret, ksPass);
            } catch (Throwable t) {
                s.close();
                if (t instanceof InterruptedException) Thread.currentThread().interrupt();
                if (t instanceof IllegalArgumentException) throw (IllegalArgumentException) t;
                throw new IllegalStateException("Elastic workers: " + redactor.redact(String.valueOf(t.getMessage())));
            }
            return s;
        } finally {
            if (registered) ACTIVE.remove(config);
        }
    }

    private void start(String secret, String ksPass) throws Exception {
        if (deps.shutdownHook()) {
            hook = new Thread(this::closeQuietly, "gatf-elastic-teardown-" + spec.runId());
            Runtime.getRuntime().addShutdownHook(hook);
        }
        secretDir = writeSecretDir(deps.tmpBase(), spec, secret, ksPass);
        if (closed.get()) {   // close() set closed before reading secretDir, so it may have missed it
            deleteQuietly(secretDir);
            throw new IllegalStateException("aborted: the run is shutting down");
        }
        deps.log().accept("Elastic workers: starting " + spec.count() + " " + ElasticWorkerPlan.modeName(spec.mode()) + " worker(s) for run "
                + spec.runId() + " (" + spec.image() + ")");
        List<String> started = List.copyOf(backend.start(secretDir));
        synchronized (this) {
            if (closed.get()) {   // closed (e.g. by the shutdown hook) while starting: close() already ran, so clean up here
                backend.teardown();
                throw new IllegalStateException("aborted: the run is shutting down");
            }
            nodes = started;
            savedDistributed = config.isDistributedLoadTests();
            savedNodes = config.getDistributedNodes();
            List<String> all = new ArrayList<>();
            if (savedDistributed && savedNodes != null) Collections.addAll(all, savedNodes);
            all.addAll(nodes);
            config.setDistributedLoadTests(true);
            config.setDistributedNodes(all.toArray(new String[0]));
            configApplied = true;
        }
        deps.log().accept("Elastic workers: " + nodes.size() + " ready: " + String.join(", ", nodes));
    }

    /** The secret dir: 0700, files 0600 (Docker mounts the dir, kubectl reads the files). */
    static Path writeSecretDir(Path base, WorkerSpec spec, String secret, String ksPass) throws IOException {
        boolean posix = FileSystems.getDefault().supportedFileAttributeViews().contains("posix");
        Files.createDirectories(base);
        Path dir = posix
                ? Files.createTempDirectory(base, "gatf-elastic-", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")))
                : Files.createTempDirectory(base, "gatf-elastic-");
        writePrivate(dir.resolve(WorkerSpec.SECRET_FILE), secret.getBytes(StandardCharsets.UTF_8), posix);
        if (spec.tls()) {
            Path ks = dir.resolve(WorkerSpec.KEYSTORE_FILE);
            Files.copy(Path.of(spec.tlsKeyStoreHostPath()), ks, StandardCopyOption.REPLACE_EXISTING);
            if (posix) Files.setPosixFilePermissions(ks, PosixFilePermissions.fromString("rw-------"));
            writePrivate(dir.resolve(WorkerSpec.KEYSTORE_PASS_FILE), ksPass.getBytes(StandardCharsets.UTF_8), posix);
        }
        return dir;
    }

    private static void writePrivate(Path p, byte[] data, boolean posix) throws IOException {
        if (posix) {
            Files.createFile(p, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        }
        Files.write(p, data);
    }

    /** The {@code host@port} nodes of this run's workers. */
    public List<String> nodes() {
        return nodes;
    }

    public WorkerSpec spec() {
        return spec;
    }

    /**
     * Tear down: workers by name and by label, the secret files, the config and the coordinator's run secret. Never
     * throws. Works on an interrupted thread (the UI's stop interrupts the run): the interrupt flag is cleared for the
     * removal commands and set again afterwards. A {@code start} still running on another thread is aborted.
     */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        backend.abort();
        boolean interrupted = Thread.interrupted();
        try {
            boolean clean = backend.teardown();
            deps.log().accept("Elastic workers: run " + spec.runId() + (clean ? " torn down" : " teardown incomplete (see above)"));
        } catch (RuntimeException e) {
            deps.log().accept("Elastic workers: teardown failed: " + redactor.redact(String.valueOf(e.getMessage())));
        } finally {
            deleteQuietly(secretDir);
            synchronized (this) {
                if (configApplied) {
                    config.setDistributedLoadTests(savedDistributed);
                    config.setDistributedNodes(savedNodes);
                    configApplied = false;
                }
            }
            if (usesEphemeral) releaseEphemeral();
            ACTIVE.remove(config);
            if (hook != null && Thread.currentThread() != hook) {
                try {
                    Runtime.getRuntime().removeShutdownHook(hook);
                } catch (IllegalStateException e) {
                    // the JVM is already shutting down: the hook is running or ran
                }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private void closeQuietly() {
        try {
            close();
        } catch (Throwable ignored) {
            // shutdown hook: nothing left to report to
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            List<Path> all = new ArrayList<>(walk.toList());
            Collections.reverse(all);
            for (Path p : all) {
                try {
                    if (Files.isRegularFile(p)) {
                        long len = Files.size(p);
                        Files.write(p, new byte[(int) Math.min(len, 1 << 20)]);   // overwrite before delete
                    }
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort; the dir is 0700
                }
            }
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static String acquireEphemeral() {
        synchronized (SECRET_LOCK) {
            if (ephemeralSecret == null) {
                byte[] b = new byte[32];
                new SecureRandom().nextBytes(b);
                ephemeralSecret = Base64.getUrlEncoder().withoutPadding().encodeToString(b);
                DistributedTransport.setRunSecret(ephemeralSecret);
            }
            ephemeralRefs++;
            return ephemeralSecret;
        }
    }

    private static void releaseEphemeral() {
        synchronized (SECRET_LOCK) {
            if (--ephemeralRefs <= 0) {
                ephemeralRefs = 0;
                ephemeralSecret = null;
                DistributedTransport.setRunSecret(null);
            }
        }
    }

    /** The jar the coordinator runs from, or null (a class directory, e.g. in tests or the IDE). */
    static String ownJar() {
        try {
            File f = new File(ElasticWorkerSession.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            return f.isFile() && f.getName().endsWith(".jar") ? f.getAbsolutePath() : null;
        } catch (Exception | Error e) {
            return null;
        }
    }
}
