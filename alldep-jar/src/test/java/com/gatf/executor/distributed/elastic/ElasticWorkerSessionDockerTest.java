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

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.distributed.DistributedTransport;

/**
 * Δ196 (R2): the whole session against a fake {@code docker} CLI (a bash script that records every call and keeps
 * container state in files): start N workers, wait for readiness, hand their nodes to the run, tear everything down,
 * restore the config, and never put the shared secret on a command line or in a log line.
 */
class ElasticWorkerSessionDockerTest {

    @TempDir
    Path tmp;
    Path state;
    Path docker;
    Path jar;
    final List<String> log = Collections.synchronizedList(new ArrayList<>());
    final AtomicLong now = new AtomicLong(1_000_000);

    static final String FAKE_DOCKER = """
            #!/usr/bin/env bash
            S='@STATE@'
            printf '%s\\n' "$*" >> "$S/argv.log"
            cmd="$1"; shift
            case "$cmd" in
              run)
                name=""; prev=""
                for a in "$@"; do [ "$prev" = "--name" ] && name="$a"; prev="$a"; done
                if [ -f "$S/fail-run" ]; then echo "docker: Error response from daemon: boom" >&2; exit 125; fi
                id=$(printf '%s' "$name" | sha256sum | cut -c1-12)
                echo "$id $name" > "$S/c-$name"; echo 0 > "$S/polls-$name"
                echo "$id" ;;
              logs)
                name="${@: -1}"; n=$(cat "$S/polls-$name" 2>/dev/null || echo 0); n=$((n+1)); echo $n > "$S/polls-$name"
                if [ $n -ge 2 ] && [ ! -f "$S/never-ready" ] && [ ! -f "$S/exit-$name" ]; then
                  echo "[INFO ] 10:00:00.000 DistributedGatfListener - Distributed GATF node listening on port 9567"
                fi ;;
              inspect)
                name="${@: -1}"; if [ -f "$S/exit-$name" ] || [ -f "$S/exit-all" ]; then echo false; else echo true; fi ;;
              port)
                name="$1"; i="${name##*-}"; echo "127.0.0.1:$((49150+i))"; echo "[::1]:$((49150+i))" ;;
              ps)
                for f in "$S"/c-*; do [ -f "$f" ] && cut -d' ' -f1 "$f"; done; true ;;
              rm)
                if [ -f "$S/fail-rm" ]; then echo "cannot remove" >&2; exit 1; fi
                for a in "$@"; do
                  case "$a" in -*) ;; *)
                    for f in "$S"/c-*; do [ -f "$f" ] || continue; read -r id nm < "$f"
                      if [ "$a" = "$id" ] || [ "$a" = "$nm" ]; then rm -f "$f"; fi; done ;;
                  esac
                done ;;
              *) echo "unknown $cmd" >&2; exit 2 ;;
            esac
            """;

    @BeforeEach
    void setUp() throws Exception {
        Assumptions.assumeFalse(File.separatorChar == '\\', "fake docker CLI is a bash script");
        Assumptions.assumeTrue(new File("/bin/bash").canExecute() || new File("/usr/bin/bash").canExecute(), "bash needed");
        state = Files.createDirectories(tmp.resolve("state"));
        docker = tmp.resolve("docker");
        Files.writeString(docker, FAKE_DOCKER.replace("@STATE@", state.toString()));
        Files.setPosixFilePermissions(docker, PosixFilePermissions.fromString("rwx------"));
        jar = Files.createFile(tmp.resolve("gatf-alldep.jar"));
        System.clearProperty("gatf.dist.secret");
        System.clearProperty("gatf.dist.secretFile");
        System.clearProperty("gatf.dist.tls");
    }

    @AfterEach
    void tearDown() {
        System.clearProperty("gatf.dist.secret");
        System.clearProperty("gatf.dist.secretFile");
        System.clearProperty("gatf.dist.tls");
        DistributedTransport.setRunSecret(null);
    }

    ElasticWorkerSession.Deps deps() {
        return new ElasticWorkerSession.Deps(ProcessRunner.SYSTEM, now::get, ms -> now.addAndGet(ms), name -> null, jar.toString(),
                tmp.resolve("tmpbase"), log::add, false);
    }

    GatfExecutorConfig loadConfig(int workers) {
        GatfExecutorConfig c = new GatfExecutorConfig();
        c.setLoadTestingEnabled(true);
        c.setLoadTestingTime(30000L);
        c.setConcurrentUserSimulationNum(12);
        ElasticWorkersConfig w = new ElasticWorkersConfig();
        w.setMode("docker");
        w.setCount(workers);
        w.setDockerBinary(docker.toString());
        w.setReadyTimeoutSeconds(10);
        c.setWorkers(w);
        return c;
    }

    List<String> argv() throws Exception {
        Path p = state.resolve("argv.log");
        return Files.exists(p) ? Files.readAllLines(p) : List.of();
    }

    long liveContainers() throws Exception {
        try (Stream<Path> s = Files.list(state)) {
            return s.filter(p -> p.getFileName().toString().startsWith("c-")).count();
        }
    }

    @Test
    void threeWorkersStartJoinTheRunAndAreRemoved() throws Exception {
        GatfExecutorConfig c = loadConfig(3);
        Path secretDir;
        String secret;
        try (ElasticWorkerSession s = ElasticWorkerSession.open(c, false, deps())) {
            assertNotNull(s);
            assertEquals(3, liveContainers());
            assertEquals(List.of("127.0.0.1@49150", "127.0.0.1@49151", "127.0.0.1@49152"), s.nodes());
            assertTrue(c.isDistributedLoadTests());
            assertArrayEquals(new String[] {"127.0.0.1@49150", "127.0.0.1@49151", "127.0.0.1@49152"}, c.getDistributedNodes());

            // an ephemeral secret is set on the coordinator for the run and mounted into every worker as a file
            secret = DistributedTransport.secret();
            assertNotNull(secret);
            assertTrue(secret.length() >= 40, "32 random bytes, base64url");
            assertNull(DistributedTransport.configuredSecret());
            List<String> runs = argv().stream().filter(l -> l.startsWith("run ")).toList();
            assertEquals(3, runs.size());
            String mount = runs.get(0).replaceAll(".*--mount type=bind,src=([^,]+),dst=/run/secrets/gatf,readonly.*", "$1");
            secretDir = Path.of(mount);
            assertEquals(secret, Files.readString(secretDir.resolve("secret"), StandardCharsets.UTF_8));
            assertEquals("rw-------", PosixFilePermissions.toString(Files.getPosixFilePermissions(secretDir.resolve("secret"))));
            assertEquals("rwx------", PosixFilePermissions.toString(Files.getPosixFilePermissions(secretDir)));
            for (String r : runs) {
                assertTrue(r.contains("--label gatf.io/run=" + s.spec().runId()), r);
                assertTrue(r.contains("-Dgatf.dist.secretFile=/run/secrets/gatf/secret"), r);
                assertTrue(r.contains("src=" + jar.toAbsolutePath() + ",dst=/opt/gatf/gatf.jar,readonly"), r);
            }
            // a nested run of the same config (a selenium retry round) reuses these workers
            assertNull(ElasticWorkerSession.open(c, true, deps()));
        }
        assertEquals(0, liveContainers(), "every container removed");
        assertTrue(argv().stream().anyMatch(l -> l.startsWith("rm -f -v gatf-worker-")), "removed by name");
        assertTrue(argv().stream().anyMatch(l -> l.startsWith("ps -aq --filter label=gatf.io/run=")), "then swept by label");
        assertFalse(Files.exists(secretDir), "secret files deleted");
        assertFalse(c.isDistributedLoadTests(), "config restored for the next run");
        assertNull(c.getDistributedNodes());
        assertNull(DistributedTransport.secret(), "the run secret is cleared");
        for (String l : argv()) assertFalse(l.contains(secret), "secret on a docker command line: " + l);
        for (String l : log) assertFalse(l.contains(secret), "secret in a log line: " + l);
    }

    @Test
    void aConfiguredSecretIsUsedAndStaticNodesAreKept() throws Exception {
        System.setProperty("gatf.dist.secret", "configured-shared-secret-123");
        GatfExecutorConfig c = loadConfig(2);
        c.setDistributedLoadTests(true);
        c.setDistributedNodes(new String[] {"static-node@9567"});
        try (ElasticWorkerSession s = ElasticWorkerSession.open(c, false, deps())) {
            assertArrayEquals(new String[] {"static-node@9567", "127.0.0.1@49150", "127.0.0.1@49151"}, c.getDistributedNodes());
            String run = argv().stream().filter(l -> l.startsWith("run ")).findFirst().orElseThrow();
            Path dir = Path.of(run.replaceAll(".*--mount type=bind,src=([^,]+),dst=/run/secrets/gatf,readonly.*", "$1"));
            assertEquals("configured-shared-secret-123", Files.readString(dir.resolve("secret")));
        }
        assertArrayEquals(new String[] {"static-node@9567"}, c.getDistributedNodes());
        assertTrue(c.isDistributedLoadTests());
        assertEquals("configured-shared-secret-123", DistributedTransport.secret(), "a configured secret is never cleared");
        for (String l : argv()) assertFalse(l.contains("configured-shared-secret-123"), l);
    }

    @Test
    void staticNodesWithoutAConfiguredSecretAreRefusedBeforeAnythingStarts() throws Exception {
        GatfExecutorConfig c = loadConfig(2);
        c.setDistributedLoadTests(true);
        c.setDistributedNodes(new String[] {"static-node@9567"});
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerSession.open(c, false, deps()));
        assertTrue(argv().isEmpty());
        // and the config is free for a later attempt
        System.setProperty("gatf.dist.secret", "now-configured-xyz");
        try (ElasticWorkerSession s = ElasticWorkerSession.open(c, false, deps())) {
            assertNotNull(s);
        }
    }

    @Test
    void aWorkerThatExitsFailsTheRunAndEverythingIsRemoved() throws Exception {
        Files.createFile(state.resolve("exit-all"));
        Files.createFile(state.resolve("never-ready"));
        GatfExecutorConfig c = loadConfig(3);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ElasticWorkerSession.open(c, false, deps()));
        assertTrue(e.getMessage().contains("exited before it was ready"), e.getMessage());
        assertEquals(0, liveContainers());
        assertNull(c.getDistributedNodes());
        assertNull(DistributedTransport.secret());
        try (Stream<Path> s = Files.list(tmp.resolve("tmpbase"))) {
            assertEquals(0, s.count(), "secret dir deleted");
        }
    }

    @Test
    void notReadyInTimeFailsAfterTeardown() throws Exception {
        Files.createFile(state.resolve("never-ready"));
        GatfExecutorConfig c = loadConfig(2);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ElasticWorkerSession.open(c, false, deps()));
        assertTrue(e.getMessage().contains("not ready after 10s: 2 of 2"), e.getMessage());
        assertEquals(0, liveContainers());
    }

    @Test
    void aFailedDockerRunStillRemovesWhatWasCreated() throws Exception {
        GatfExecutorConfig c = loadConfig(3);
        // the first run succeeds, then the daemon starts failing
        Path flag = state.resolve("fail-run");
        ProcessRunner failSecond = (argv, stdin, t) -> {
            ProcessRunner.Result r = ProcessRunner.SYSTEM.run(argv, stdin, t);
            if (argv.get(1).equals("run") && !Files.exists(flag)) {
                try {
                    Files.createFile(flag);
                } catch (Exception ex) {
                    throw new RuntimeException(ex);
                }
            }
            return r;
        };
        ElasticWorkerSession.Deps d = new ElasticWorkerSession.Deps(failSecond, now::get, ms -> now.addAndGet(ms), n -> null, jar.toString(),
                tmp.resolve("tmpbase"), log::add, false);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> ElasticWorkerSession.open(c, false, d));
        assertTrue(e.getMessage().contains("cannot start worker"), e.getMessage());
        assertTrue(e.getMessage().contains("boom"), e.getMessage());
        assertEquals(0, liveContainers());
    }

    @Test
    void aFailingRemovalIsLoggedWithTheCleanupCommandAndCloseNeverThrows() throws Exception {
        GatfExecutorConfig c = loadConfig(1);
        ElasticWorkerSession s = ElasticWorkerSession.open(c, false, deps());
        Files.createFile(state.resolve("fail-rm"));
        s.close();
        s.close();   // idempotent
        assertTrue(log.stream().anyMatch(l -> l.contains("docker rm -f $(docker ps -aq --filter label=gatf.io/run=")), String.join("\n", log));
        assertTrue(log.stream().anyMatch(l -> l.contains("teardown incomplete")));
        assertNull(c.getDistributedNodes(), "config restored even when removal failed");
    }

    @Test
    void notADistributedRunStartsNothing() throws Exception {
        GatfExecutorConfig c = loadConfig(3);
        c.setConcurrentUserSimulationNum(1);
        assertNull(ElasticWorkerSession.open(c, false, deps()));
        assertTrue(argv().isEmpty());
        assertTrue(log.stream().anyMatch(l -> l.contains("is ignored")));
        GatfExecutorConfig none = new GatfExecutorConfig();
        assertNull(ElasticWorkerSession.open(none, false));
    }

    @Test
    void twoSessionsShareOneEphemeralSecretUntilTheLastCloses() throws Exception {
        GatfExecutorConfig a = loadConfig(1);
        GatfExecutorConfig b = loadConfig(1);
        ElasticWorkerSession sa = ElasticWorkerSession.open(a, false, deps());
        String secret = DistributedTransport.secret();
        ElasticWorkerSession sb = ElasticWorkerSession.open(b, false, deps());
        assertSame(secret, DistributedTransport.secret());
        sa.close();
        assertEquals(secret, DistributedTransport.secret(), "b's workers still need it");
        sb.close();
        assertNull(DistributedTransport.secret());
    }

    @Test
    void tlsMountsTheKeystoreAndPasswordAsFiles() throws Exception {
        System.setProperty("gatf.dist.tls", "true");
        Path ks = Files.write(tmp.resolve("worker.p12"), new byte[] {1, 2, 3});
        GatfExecutorConfig c = loadConfig(1);
        c.getWorkers().setTlsKeyStore(ks.toString());
        c.getWorkers().setTlsKeyStorePasswordEnv("GATF_KS_PASS");
        ElasticWorkerSession.Deps noPass = deps();
        assertThrows(IllegalArgumentException.class, () -> ElasticWorkerSession.open(c, false, noPass));
        ElasticWorkerSession.Deps d = new ElasticWorkerSession.Deps(ProcessRunner.SYSTEM, now::get, ms -> now.addAndGet(ms),
                n -> n.equals("GATF_KS_PASS") ? "keystore-pass-456" : null, jar.toString(), tmp.resolve("tmpbase"), log::add, false);
        try (ElasticWorkerSession s = ElasticWorkerSession.open(c, false, d)) {
            String run = argv().stream().filter(l -> l.startsWith("run ")).findFirst().orElseThrow();
            Path dir = Path.of(run.replaceAll(".*--mount type=bind,src=([^,]+),dst=/run/secrets/gatf,readonly.*", "$1"));
            assertEquals("keystore-pass-456", Files.readString(dir.resolve("keystore-pass")));
            assertArrayEquals(new byte[] {1, 2, 3}, Files.readAllBytes(dir.resolve("keystore")));
            assertTrue(run.contains("-Dgatf.dist.tls=true"), run);
        }
        for (String l : argv()) assertFalse(l.contains("keystore-pass-456"), l);
        for (String l : log) assertFalse(l.contains("keystore-pass-456"), l);
        assertFalse(log.stream().anyMatch(l -> l.contains("in the clear")), "no cleartext warning with TLS");
    }
}
