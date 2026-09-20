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

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.distributed.DistributedTransport;

/**
 * Δ196: regression cases from the blind verifier round: teardown on an interrupted thread (the UI's stop), the
 * shutdown hook closing while start() runs, a broken secret file failing closed, short secrets redacted, hostile
 * {@code docker port} output, and the stricter CLI / context / memory validation.
 */
class ElasticWorkerAdversarialTest {

    @TempDir
    Path tmp;
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final AtomicLong now = new AtomicLong(1_000_000);

    @AfterEach
    void clean() {
        System.clearProperty("gatf.dist.secret");
        System.clearProperty("gatf.dist.secretFile");
        System.clearProperty("gatf.dist.tls");
        DistributedTransport.setRunSecret(null);
        Thread.interrupted();
    }

    /** In-memory docker: live containers by id; run of worker 1 can be held. */
    static class MemDocker implements ProcessRunner {
        final Map<String, String> live = new ConcurrentHashMap<>();
        volatile String logsOut = "Distributed GATF node listening on port 9567";
        volatile String inspectOut = "true";
        volatile CountDownLatch blockRun1;
        final CountDownLatch inRun1 = new CountDownLatch(1);

        static String id(String n) {
            return String.format("%012x", (long) n.hashCode() & 0xffffffffL);
        }

        @Override
        public Result run(List<String> a, byte[] stdin, long t) {
            switch (a.get(1)) {
                case "run": {
                    String name = a.get(a.indexOf("--name") + 1);
                    if (name.endsWith("-1") && blockRun1 != null) {
                        inRun1.countDown();
                        try {
                            blockRun1.await();
                        } catch (InterruptedException e) {
                            throw new RuntimeException(e);
                        }
                    }
                    live.put(id(name), name);
                    return new Result(0, id(name));
                }
                case "logs":
                    return new Result(0, logsOut);
                case "inspect":
                    return new Result(0, inspectOut);
                case "port": {
                    String n = a.get(2);
                    return new Result(0, "127.0.0.1:4915" + n.charAt(n.length() - 1));
                }
                case "ps":
                    return new Result(0, String.join("\n", live.keySet()));
                case "rm":
                    for (String x : a.subList(4, a.size())) {
                        live.remove(x);
                        live.values().remove(x);
                    }
                    return new Result(0, "");
                default:
                    return new Result(2, "unknown");
            }
        }
    }

    GatfExecutorConfig cfg(int n) throws Exception {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setLoadTestingEnabled(true);
        c.setLoadTestingTime(30000L);
        c.setConcurrentUserSimulationNum(12);
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("docker");
        w.setCount(n);
        w.setJar(Files.createFile(tmp.resolve("g" + System.nanoTime() + ".jar")).toString());
        w.setReadyTimeoutSeconds(10);
        c.setWorkers(w);
        return c;
    }

    ElasticWorkerSession.Deps deps(ProcessRunner r) {
        return new ElasticWorkerSession.Deps(r, now::get, ms -> now.addAndGet(ms), n -> null, null, tmp.resolve("base"), log::add, false);
    }

    /** A bash fake named {@code docker} (the CLI name rule) in its own directory. */
    Path fakeDocker(String dir, String body) throws Exception {
        Assumptions.assumeFalse(File.separatorChar == '\\', "fake docker CLI is a bash script");
        Path d = Files.createDirectories(tmp.resolve(dir));
        Path docker = d.resolve("docker");
        Files.writeString(docker, body);
        Files.setPosixFilePermissions(docker, PosixFilePermissions.fromString("rwx------"));
        return docker;
    }

    static long containers(Path state) throws IOException {
        try (Stream<Path> s = Files.list(state)) {
            return s.filter(p -> p.getFileName().toString().startsWith("c-")).count();
        }
    }

    @Test
    void closeOnAnInterruptedThreadRemovesTheContainers() throws Exception {
        Path state = Files.createDirectories(tmp.resolve("state"));
        Path docker = fakeDocker("bin1", """
                #!/usr/bin/env bash
                S='@S@'
                case "$1" in
                  run) n=""; p=""; for a in "$@"; do [ "$p" = "--name" ] && n="$a"; p="$a"; done; touch "$S/c-$n"; echo abcdef123456 ;;
                  logs) echo "Distributed GATF node listening on port 9567" ;;
                  inspect) echo true ;;
                  port) echo "127.0.0.1:49153" ;;
                  ps) true ;;
                  rm) sleep 0.3; shift 3; for a in "$@"; do rm -f "$S/c-$a"; done ;;
                esac
                """.replace("@S@", state.toString()));
        GatfExecutorConfig c = cfg(2);
        c.getWorkers().setDockerBinary(docker.toString());
        ElasticWorkerSession s = ElasticWorkerSession.open(c, false, deps(ProcessRunner.SYSTEM));
        assertEquals(2, containers(state));
        Thread.currentThread().interrupt();   // the UI's stop interrupts the run thread
        s.close();
        assertTrue(Thread.interrupted(), "the interrupt is kept for the caller");
        assertEquals(0, containers(state), "containers left after close() on an interrupted thread: " + log);
    }

    @Test
    void interruptDuringOpenStillRemovesEverything() throws Exception {
        Path state = Files.createDirectories(tmp.resolve("st2"));
        Path docker = fakeDocker("bin2", """
                #!/usr/bin/env bash
                S='@S@'
                case "$1" in
                  run) n=""; p=""; for a in "$@"; do [ "$p" = "--name" ] && n="$a"; p="$a"; done; touch "$S/c-$n"; case "$n" in *-1) sleep 2;; esac; echo abcdef123456 ;;
                  ps) for f in "$S"/c-*; do [ -f "$f" ] && echo abcdef123456; done; true ;;
                  rm) sleep 0.2; for f in "$S"/c-*; do rm -f "$f"; done ;;
                  *) echo true ;;
                esac
                """.replace("@S@", state.toString()));
        GatfExecutorConfig c = cfg(2);
        c.getWorkers().setDockerBinary(docker.toString());
        Exception[] thrown = new Exception[1];
        boolean[] stillInterrupted = new boolean[1];
        Thread t = new Thread(() -> {
            try {
                ElasticWorkerSession.open(c, false, deps(ProcessRunner.SYSTEM));
            } catch (Exception e) {
                thrown[0] = e;
                stillInterrupted[0] = Thread.currentThread().isInterrupted();
            }
        });
        t.start();
        Thread.sleep(700);
        t.interrupt();
        t.join(10000);
        assertTrue(thrown[0] instanceof IllegalStateException, String.valueOf(thrown[0]));
        assertTrue(stillInterrupted[0], "the caller still sees the interrupt");
        assertEquals(0, containers(state), String.valueOf(log));
        assertNull(c.getDistributedNodes());
    }

    /** What the shutdown hook does: close() on another thread while start() is inside docker run of worker 1. */
    @Test
    void closeDuringStartLeavesNoContainerAndDoesNotTouchTheConfig() throws Exception {
        MemDocker d = new MemDocker();
        d.blockRun1 = new CountDownLatch(1);
        GatfExecutorConfig c = cfg(3);
        WorkerSpec spec = ElasticWorkerPlan.resolve(c.getWorkers(), "20261116-000000-abcdef", false, null);
        ElasticRedactor red = new ElasticRedactor();
        WorkerBackend be = WorkerBackend.of(spec, d, red, log::add, now::get, ms -> now.addAndGet(ms));
        Constructor<ElasticWorkerSession> k = ElasticWorkerSession.class.getDeclaredConstructor(GatfExecutorConfig.class, WorkerSpec.class,
                WorkerBackend.class, ElasticRedactor.class, ElasticWorkerSession.Deps.class, boolean.class);
        k.setAccessible(true);
        ElasticWorkerSession s = k.newInstance(c, spec, be, red, deps(d), false);
        Method start = ElasticWorkerSession.class.getDeclaredMethod("start", String.class, String.class);
        start.setAccessible(true);
        ExecutorService ex = Executors.newSingleThreadExecutor();
        Future<?> f = ex.submit(() -> {
            start.invoke(s, "secret-value-123456", null);
            return null;
        });
        assertTrue(d.inRun1.await(5, TimeUnit.SECONDS));
        s.close();
        d.blockRun1.countDown();
        ExecutionException e = assertThrows(ExecutionException.class, () -> f.get(10, TimeUnit.SECONDS));
        assertTrue(String.valueOf(e.getCause().getCause()).contains("aborted"), String.valueOf(e.getCause()));
        ex.shutdown();
        assertTrue(d.live.isEmpty(), "containers started after the hook's teardown: " + d.live.values());
        assertNull(c.getDistributedNodes(), "config mutated after close");
        try (Stream<Path> b = Files.list(tmp.resolve("base"))) {
            assertEquals(0, b.count(), "secret dir deleted");
        }
    }

    @Test
    void aBrokenSecretFileFailsClosed() throws Exception {
        System.setProperty("gatf.dist.secretFile", tmp.resolve("does-not-exist").toString());
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        Output o = new Output(bo);
        o.writeInt(DistributedTransport.PROTOCOL_VERSION);   // a coordinator with no secret
        o.flush();
        assertEquals(0, DistributedTransport.serverHandshakeVersion(new Input(new ByteArrayInputStream(bo.toByteArray()))));
        IOException ioe = assertThrows(IOException.class, () -> DistributedTransport.serverSocket(0));
        assertTrue(ioe.getMessage().contains("refusing to listen"));
        Files.writeString(tmp.resolve("empty"), "");
        System.setProperty("gatf.dist.secretFile", tmp.resolve("empty").toString());
        assertThrows(IOException.class, () -> DistributedTransport.serverSocket(0));
        // an explicit gatf.dist.secret still wins, as before
        System.setProperty("gatf.dist.secret", "explicit-secret");
        DistributedTransport.serverSocket(0).close();
    }

    @Test
    void secretsOfAnyLengthAreRedactedFromWorkerLogs() throws Exception {
        for (String sec : new String[] {"configured-secret-777", "abc"}) {
            System.setProperty("gatf.dist.secret", sec);
            MemDocker d = new MemDocker();
            d.logsOut = "starting with secret " + sec;
            d.inspectOut = "false";
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> ElasticWorkerSession.open(cfg(1), false, deps(d)));
            assertFalse(e.getMessage().contains(sec), e.getMessage());
            assertTrue(e.getMessage().contains(ElasticRedactor.MASK), e.getMessage());
        }
    }

    /**
     * Known limitation, kept on purpose: while an elastic run with an ephemeral secret is open, the run secret is
     * JVM-wide, so another distributed run in the same JVM presents it too. Documented on the how-to page.
     */
    @Test
    void theEphemeralSecretIsJvmWideWhileARunIsOpen() throws Exception {
        try (ElasticWorkerSession s = ElasticWorkerSession.open(cfg(1), false, deps(new MemDocker()))) {
            assertTrue(DistributedTransport.secret() != null);
        }
        assertNull(DistributedTransport.secret());
    }

    @Test
    void hostileDockerPortOutputs() throws Exception {
        WorkerSpec spec = ElasticWorkerPlan.resolve(cfg(1).getWorkers(), "r-1", false, null);
        assertEquals("127.0.0.1@49153", WorkerCommands.dockerNode(spec, 0, "WARNING: x:\n127.0.0.1:49153"));
        for (String out : new String[] {"127.0.0.1:99999", "127.0.0.1:0", "127.0.0.1:123456789012", "", "garbage", "host:"}) {
            assertThrows(IllegalStateException.class, () -> WorkerCommands.dockerNode(spec, 0, out), out);
        }
        ElasticWorkersConfig w = cfg(1).getWorkers();
        w.setPublishHost("10.0.0.7");
        WorkerSpec onNic = ElasticWorkerPlan.resolve(w, "r-1", false, null);
        assertEquals("10.0.0.7@5", WorkerCommands.dockerNode(onNic, 0, "[::]:5"), "a wildcard answer means the publish host");
    }

    @Test
    void cliContextAndMemoryValidation() throws Exception {
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("k8s");
        w.setCount(2);
        w.setImage("reg/gatf:1");
        for (String ctx : new String[] {"kind-kind", "arn:aws:eks:us-east-1:1:cluster/x", "admin@cluster", "gke_p_z_c"}) {
            w.setKubeContext(ctx);
            assertEquals(ctx, ElasticWorkerPlan.resolve(w, "r-1", false, null).kubeContext());
        }
        w.setKubeContext("--token=x");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r-1", false, null));
        w.setKubeContext(null);
        for (String bad : new String[] {"/bin/sh", "python3", "/usr/bin/docker"}) {
            w.setKubectlBinary(bad);
            assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(w, "r-1", false, null), bad);
        }
        for (String ok : new String[] {"kubectl", "/usr/local/bin/kubectl", "oc"}) {
            w.setKubectlBinary(ok);
            assertEquals(ok, ElasticWorkerPlan.resolve(w, "r-1", false, null).binary());
        }
        ElasticWorkersConfig d = cfg(1).getWorkers();
        for (String ok : new String[] {"podman", "/usr/bin/docker", "nerdctl"}) {
            d.setDockerBinary(ok);
            assertEquals(ok, ElasticWorkerPlan.resolve(d, "r-1", false, null).binary());
        }
        d.setDockerBinary("/bin/bash");
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(d, "r-1", false, null));
        d.setDockerBinary(null);
        d.setMemory("100m");   // milli-bytes in Kubernetes, MB in Docker: refused
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerPlan.resolve(d, "r-1", false, null));
        d.setMemory("512M");
        assertEquals("512m", WorkerCommands.dockerMemory(ElasticWorkerPlan.resolve(d, "r-1", false, null).memory()));
    }

    @Test
    void compareModeStartsNoWorkers() throws Exception {
        GatfExecutorConfig c = cfg(2);
        c.setCompareEnabled(true);
        com.gatf.executor.dataprovider.GatfTestDataConfig td = new com.gatf.executor.dataprovider.GatfTestDataConfig();
        td.setCompareEnvBaseUrls(new ArrayList<>(List.of("http://a", "http://b")));
        c.setGatfTestDataConfig(td);
        MemDocker d = new MemDocker();
        assertNull(ElasticWorkerSession.open(c, false, deps(d)));
        assertTrue(d.live.isEmpty());
    }
}
