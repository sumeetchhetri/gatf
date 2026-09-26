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
package com.gatf.executor.perf.metrics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

class MetricsPipelineTest {

    static MetricsExporter exporter(String type, String url) {
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType(type);
        c.setUrl(url);
        List<String> problems = new ArrayList<String>();
        MetricsExporter e = MetricsExporter.of(c, k -> null, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        return e;
    }

    static MetricSnapshot snap(String phase, double v) {
        return new MetricSnapshot(System.currentTimeMillis(), phase,
                List.of(MetricPoint.gauge("g", "1", v, Map.of("run", "t"), System.currentTimeMillis())));
    }

    @Test
    void fullQueueDropsAndCountsButNeverBlocksAndTheFinalSnapshotStillArrives() throws Exception {
        CountDownLatch release = new CountDownLatch(1);
        List<byte[]> bodies = new CopyOnWriteArrayList<byte[]>();
        MetricsTransport slow = (u, h, b, t) -> {
            release.await(5, TimeUnit.SECONDS);   // an exporter stuck on the network
            bodies.add(b);
            return 204;
        };
        List<String> log = Collections.synchronizedList(new ArrayList<String>());
        MetricsPipeline p = new MetricsPipeline(List.of(exporter("influx", "http://127.0.0.1:1/write")), slow, 4, 50, 1000, null,
                System::currentTimeMillis, log::add);
        p.offer(snap("running", 0));
        Thread.sleep(150);   // first push now blocks in the transport
        long t0 = System.nanoTime();
        int accepted = 0;
        for (int i = 1; i <= 50; i++) if (p.offer(snap("running", i))) accepted++;
        long tookMs = (System.nanoTime() - t0) / 1_000_000;
        assertTrue(tookMs < 200, "offer never blocks: " + tookMs + " ms");
        assertTrue(accepted <= 4, "bounded: " + accepted);
        assertEquals(50 - accepted, p.dropped(), "every refused snapshot is counted");
        release.countDown();
        assertTrue(p.close(snap(MetricSnapshot.FINAL, 999), 3000), "finished in time");
        String all = new String(bodies.get(bodies.size() - 1), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(all.contains("value=999"), "the final snapshot is never dropped: " + all);
        assertFalse(p.offer(snap("running", 1)), "closed");
    }

    @Test
    void failingExportersNeverThrowAndAreCountedAndLoggedWithoutSecrets() {
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType("otlp");
        c.setName("collector");
        c.setUrl("http://user:pw-supersecret-123@127.0.0.1:1/v1/metrics?api_key=KEY-0123456789abcdef");
        c.getHeaders().put("Authorization", "env:GATF_TEST_TOKEN");
        List<String> problems = new ArrayList<String>();
        MetricsExporter e = MetricsExporter.of(c, k -> k.equals("GATF_TEST_TOKEN") ? "Bearer tok-ABCDEFGHIJKLMNOP" : null, problems);
        assertTrue(problems.isEmpty(), problems.toString());
        assertEquals("Bearer tok-ABCDEFGHIJKLMNOP", e.headers().get("Authorization"));
        AtomicInteger calls = new AtomicInteger();
        MetricsTransport boom = (u, h, b, t) -> {
            if (calls.incrementAndGet() % 2 == 0) return 500;
            throw new java.io.IOException("connect to " + u + " with " + h.get("Authorization") + " failed");
        };
        List<String> log = Collections.synchronizedList(new ArrayList<String>());
        MetricsPipeline p = new MetricsPipeline(List.of(e), boom, 16, 30, 500, () -> snap("running", 1), System::currentTimeMillis, log::add);
        for (int i = 0; i < 5; i++) p.offer(snap("running", i));
        assertTrue(p.close(snap(MetricSnapshot.FINAL, 2), 2000));
        assertTrue(e.failed() >= 1, "failures counted");
        assertEquals(0, e.sent());
        assertFalse(log.isEmpty(), "first failure logged");
        String joined = String.join("\n", log);
        for (String secret : new String[] { "tok-ABCDEFGHIJKLMNOP", "pw-supersecret-123", "KEY-0123456789abcdef", "ABCDEFGHIJKL" }) {
            assertFalse(joined.contains(secret), "secret in log: " + joined);
        }
        assertTrue(joined.contains("collector") && joined.contains("127.0.0.1:1/v1/metrics"), joined);
        assertFalse(e.where().contains("api_key") || e.where().contains("user"), e.where());
    }

    @Test
    void hungExporterBoundsClose() {
        MetricsTransport hang = (u, h, b, t) -> {
            Thread.sleep(10_000);
            return 200;
        };
        List<String> log = Collections.synchronizedList(new ArrayList<String>());
        MetricsPipeline p = new MetricsPipeline(List.of(exporter("prometheus", "http://127.0.0.1:1/api/v1/write")), hang, 8, 10_000, 100,
                null, System::currentTimeMillis, log::add);
        long t0 = System.nanoTime();
        boolean done = p.close(snap(MetricSnapshot.FINAL, 1), 300);
        long ms = (System.nanoTime() - t0) / 1_000_000;
        assertFalse(done);
        assertTrue(ms < 1500, "close waited " + ms + " ms");
        assertTrue(String.join("\n", log).contains("did not finish"), log.toString());
    }

    @Test
    void listenersGetEverySnapshotOffTheRunThreadAndTheirErrorsAreSwallowed() throws Exception {
        List<String> got = new CopyOnWriteArrayList<String>();
        String runThread = Thread.currentThread().getName();
        long errs0 = LoadMetricsBus.listenerErrors();
        try (AutoCloseable a = LoadMetricsBus.subscribe(s -> got.add(s.phase + "@" + Thread.currentThread().getName()));
                AutoCloseable b = LoadMetricsBus.subscribe(s -> { throw new IllegalStateException("bad listener"); })) {
            assertTrue(LoadMetricsBus.hasListeners());
            MetricsPipeline p = new MetricsPipeline(List.of(), (u, h, x, t) -> 200, 8, 40, 100, () -> snap("running", 1),
                    System::currentTimeMillis, s -> {});
            p.offer(snap("running", 0));
            Thread.sleep(200);
            p.close(snap(MetricSnapshot.FINAL, 1), 1000);
            long deadline = System.currentTimeMillis() + 2000;   // listeners are fed asynchronously (own thread)
            while ((got.isEmpty() || !got.get(got.size() - 1).startsWith("final@")) && System.currentTimeMillis() < deadline) Thread.sleep(10);
        }
        assertFalse(LoadMetricsBus.hasListeners() && got.isEmpty());
        assertTrue(got.size() >= 3, "first + ticks + final: " + got);
        assertTrue(got.get(got.size() - 1).startsWith("final@"), got.toString());
        for (String g : got) assertFalse(g.endsWith("@" + runThread), "delivered on the worker: " + g);
        assertTrue(LoadMetricsBus.listenerErrors() - errs0 >= 3, "listener errors swallowed and counted");
    }

    @Test
    void badExporterConfigsAreRefusedWithAReason() {
        List<String> problems = new ArrayList<String>();
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType("statsd");
        c.setUrl("http://x/");
        assertEquals(null, MetricsExporter.of(c, k -> null, problems));
        c.setType("influx");
        c.setUrl("file:///etc/passwd");
        assertEquals(null, MetricsExporter.of(c, k -> null, problems));
        c.setUrl("http://influx:8086/write?db=gatf");
        c.getHeaders().put("Authorization", "env:NOT_SET_ANYWHERE");
        MetricsExporter e = MetricsExporter.of(c, k -> null, problems);
        assertTrue(e != null && !e.headers().containsKey("Authorization"));
        assertEquals(3, problems.size(), problems.toString());
        assertTrue(problems.get(0).contains("statsd") && problems.get(1).contains("http(s)") && problems.get(2).contains("NOT_SET_ANYWHERE"),
                problems.toString());
        assertEquals(URI.create("http://influx:8086/write?db=gatf"), e.url);
    }

    @Test
    void configDefaultsAndActivation() {
        LoadMetricsConfig c = new LoadMetricsConfig();
        assertFalse(c.active(), "no exporters: off");
        c.setExporters(new LoadMetricsExporterConfig[] { new LoadMetricsExporterConfig() });
        assertTrue(c.active());
        c.setEnabled(false);
        assertFalse(c.active());
        assertEquals(5000, c.intervalOrDefault());
        c.setIntervalMs(10);
        assertEquals(250, c.intervalOrDefault());
        assertEquals(2000, c.timeoutOrDefault());
        assertEquals(256, c.queueOrDefault());
        c.setQueueCapacity(Integer.MAX_VALUE);
        assertEquals(100_000, c.queueOrDefault());
    }

    /** Verifier round 1, MAJOR 1: a receiver that sends headers and then stalls in the body. */
    static java.net.ServerSocket stallingServer() throws Exception {
        java.net.ServerSocket ss = new java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (!ss.isClosed()) {
                try {
                    java.net.Socket c = ss.accept();
                    new Thread(() -> {
                        try {
                            byte[] buf = new byte[65536];
                            c.getInputStream().read(buf);
                            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 100\r\n\r\nab".getBytes());
                            c.getOutputStream().flush();
                            Thread.sleep(30_000);
                        } catch (Exception ignore) {
                        }
                    }).start();
                } catch (Exception e) {
                    return;
                }
            }
        });
        t.setDaemon(true);
        t.start();
        return ss;
    }

    @Test
    void aStalledBodyIsBoundedAndDoesNotStarveTheNextExporter() throws Exception {
        try (java.net.ServerSocket stall = stallingServer()) {
            long t0 = System.nanoTime();
            try {
                MetricsTransport.JDK.post(URI.create("http://127.0.0.1:" + stall.getLocalPort() + "/w"), Map.of(), new byte[] { 1 }, 500);
                org.junit.jupiter.api.Assertions.fail("a stalled body must time out");
            } catch (Exception expected) {
                assertTrue(expected instanceof java.net.http.HttpTimeoutException, String.valueOf(expected));
            }
            long ms = (System.nanoTime() - t0) / 1_000_000;
            assertTrue(ms < 2000, "bounded: " + ms + " ms");

            List<byte[]> good = new CopyOnWriteArrayList<byte[]>();
            MetricsTransport mixed = (u, h, b, t) -> {
                if (u.getPort() == stall.getLocalPort()) return MetricsTransport.JDK.post(u, h, b, t);
                good.add(b);
                return 204;
            };
            MetricsExporter first = exporter("influx", "http://127.0.0.1:" + stall.getLocalPort() + "/write");
            MetricsExporter second = exporter("influx", "http://127.0.0.1:2/write");
            MetricsPipeline p = new MetricsPipeline(List.of(first, second), mixed, 8, 10_000, 300, null, System::currentTimeMillis, s -> {});
            assertTrue(p.close(snap(MetricSnapshot.FINAL, 7), 2000), "finished within the bound");
            assertEquals(1, good.size(), "the exporter after the stalled one still got the final push");
            assertEquals(1, first.failed(), "the stall is counted as a failure");
        }
    }

    @Test
    void aStuckListenerNeverDelaysTheExporters() throws Exception {
        CountDownLatch never = new CountDownLatch(1);
        List<byte[]> bodies = new CopyOnWriteArrayList<byte[]>();
        try (@SuppressWarnings("unused") AutoCloseable a = LoadMetricsBus.subscribe(s -> {
            try {
                never.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        })) {
            MetricsPipeline p = new MetricsPipeline(List.of(exporter("influx", "http://127.0.0.1:1/write")), (u, h, b, t) -> {
                bodies.add(b);
                return 204;
            }, 4, 30, 300, () -> snap("running", 1), System::currentTimeMillis, s -> {});
            for (int i = 0; i < 20; i++) p.offer(snap("running", i));
            Thread.sleep(150);
            assertTrue(p.close(snap(MetricSnapshot.FINAL, 5), 2000), "the stuck listener does not hold the worker");
            String lastBody = new String(bodies.get(bodies.size() - 1), java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(lastBody.contains("value=5"), lastBody);
            assertTrue(p.listenerDropped() > 0, "the listener's overflow is counted");
            // no exporters, offers paced so the worker keeps up: only the stuck listener loses snapshots
            MetricsPipeline q = new MetricsPipeline(List.of(), (u, h, b, t) -> 204, 4, 10_000, 300, null, System::currentTimeMillis, s -> {});
            for (int i = 0; i < 20; i++) {
                q.offer(snap("running", i));
                Thread.sleep(3);
            }
            q.close(snap(MetricSnapshot.FINAL, 5), 2000);
            assertTrue(q.listenerDropped() > 0, "listener drops counted");
            assertEquals(0, q.dropped(), "and not as exporter drops");
        } finally {
            never.countDown();
        }
    }

    @Test
    void finalSnapshotIsBuiltAfterTheDrainSoItsDropCountIsComplete() {
        CountDownLatch hold = new CountDownLatch(1);
        MetricsPipeline p = new MetricsPipeline(List.of(exporter("influx", "http://127.0.0.1:1/write")), (u, h, b, t) -> {
            hold.await(3, TimeUnit.SECONDS);
            return 204;
        }, 2, 20, 1000, null, System::currentTimeMillis, s -> {});
        p.offer(snap("running", 0));
        for (int i = 0; i < 10; i++) p.offer(snap("running", i));
        long[] seen = { -1 };
        hold.countDown();
        p.closeWith(() -> {
            seen[0] = p.dropped();
            return snap(MetricSnapshot.FINAL, 1);
        }, 3000);
        assertEquals(p.dropped(), seen[0], "the final snapshot sees every drop");
    }

    @Test
    void onlySensitiveHeadersAreSecretsAndQueryStringsNeverReachTheLog() {
        LoadMetricsExporterConfig c = new LoadMetricsExporterConfig();
        c.setType("otlp");
        c.setUrl("http://127.0.0.1:1/v1/metrics?access_token=AT-zzzzyyyyxxxx-9999");
        c.getHeaders().put("X-Org", "loadteam");
        c.getHeaders().put("X-Api-Key", "k-1234567890");
        MetricsExporter e = MetricsExporter.of(c, k -> null, new ArrayList<String>());
        assertEquals("loadteam rocks", MetricLabels.value("loadteam rocks"), "a plain header value is not a secret");
        assertEquals(MetricLabels.MASK, MetricLabels.value("k-1234567890"));
        assertEquals(MetricLabels.MASK, MetricLabels.value("x AT-zzzzyyyyxxxx-9999"), "access_token is a secret");
        assertEquals("connect to http://h/x?... failed", MetricsPipeline.noQuery("connect to http://h/x?token=abc&b=2 failed"));
        List<String> log = Collections.synchronizedList(new ArrayList<String>());
        MetricsPipeline p = new MetricsPipeline(List.of(e), (u, h, b, t) -> {
            throw new java.io.IOException("refused: " + u + "?jwt=eyJhbGciOi.payload");
        }, 4, 10_000, 300, null, System::currentTimeMillis, log::add);
        p.close(snap(MetricSnapshot.FINAL, 1), 2000);
        String joined = String.join("\n", log);
        assertFalse(joined.contains("AT-zzzz") || joined.contains("eyJhbGciOi"), joined);
    }

    @Test
    void theLengthCapNeverSplitsASurrogatePair() {
        String v = MetricLabels.value("a".repeat(199) + "\uD83D\uDE00");
        assertEquals(199, v.length());
        assertFalse(Character.isHighSurrogate(v.charAt(v.length() - 1)));
    }

    /** Verifier round 2: the listener thread ends with the worker, whatever ends the worker; an offered FINAL is just data. */
    @Test
    void theListenerThreadNeverOutlivesTheWorkerAndOfferedFinalsDoNotStopIt() throws Exception {
        List<String> got = new CopyOnWriteArrayList<String>();
        try (@SuppressWarnings("unused") AutoCloseable a = LoadMetricsBus.subscribe(s -> got.add(s.phase))) {
            MetricsPipeline p = new MetricsPipeline(List.of(), (u, h, b, t) -> 200, 8, 10_000, 100, null, System::currentTimeMillis, s -> {});
            p.offer(snap(MetricSnapshot.FINAL, 1));   // an outside caller offering a FINAL
            p.offer(snap("running", 2));
            Thread.sleep(100);
            p.close(snap(MetricSnapshot.FINAL, 3), 1000);
            for (int i = 0; i < 200 && got.size() < 3; i++) Thread.sleep(10);
            assertEquals(List.of("final", "running", "final"), got);
            long before = listenerThreads();
            for (int i = 0; i < 10; i++) {
                MetricsPipeline q = new MetricsPipeline(List.of(), (u, h, b, t) -> 200, 8, 20, 100, () -> snap("running", 1),
                        System::currentTimeMillis, s -> {});
                Thread.sleep(60);   // the dispatcher is up
                for (Thread t : Thread.getAllStackTraces().keySet()) if (t.getName().equals("gatf-load-metrics")) t.interrupt();
            }
            Thread.sleep(300);
            assertTrue(listenerThreads() <= before, "interrupted workers leave no listener thread: " + listenerThreads() + " > " + before);
        }
    }

    static long listenerThreads() {
        return Thread.getAllStackTraces().keySet().stream().filter(t -> t.isAlive() && t.getName().equals("gatf-load-metrics-listeners")).count();
    }
}
