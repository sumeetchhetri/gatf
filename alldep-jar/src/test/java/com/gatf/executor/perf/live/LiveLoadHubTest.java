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
package com.gatf.executor.perf.live;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.executor.perf.metrics.LoadMetrics;
import com.gatf.executor.perf.metrics.LoadMetricsBus;
import com.gatf.executor.perf.metrics.MetricSnapshot;
import com.gatf.executor.perf.metrics.MetricsTransport;
import com.gatf.executor.perf.metrics.SummaryMetrics;

class LiveLoadHubTest {

    static final MetricsTransport NO_NETWORK = (url, headers, body, timeoutMs) -> {
        throw new AssertionError("the live view never pushes anywhere");
    };

    static LoadMetrics.Case loadCase() {
        LoadMetrics.Case c = new LoadMetrics.Case();
        c.scenario = "orders";
        c.method = "GET";
        c.url = "http://127.0.0.1:9/orders?token=abc";
        c.tool = "vegeta";
        c.users = 8;
        c.targetRps = 100;
        return c;
    }

    static MetricSnapshot running(long t) {
        return new MetricSnapshot(t, MetricSnapshot.RUNNING, SummaryMetrics.progress(LiveLoadFramesTest.tags(), 3, 0, t, 0));
    }

    @Test
    void noViewNoListenerSoLoadRunsAreUnchanged() {
        LiveLoadHub hub = new LiveLoadHub(10, 0);
        assertFalse(hub.subscribed());
        // nothing else subscribed in this test: a case begun now samples nothing (the Δ170 no-op session)
        if (!LoadMetricsBus.hasListeners()) {
            assertFalse(LoadMetrics.begin(null, loadCase(), NO_NETWORK, System::currentTimeMillis, k -> null, s -> {}).isActive());
        }
    }

    @Test
    void subscribedOnlyWhileAViewIsAttached() throws Exception {
        LiveLoadHub hub = new LiveLoadHub(10, 0);
        LiveLoadHub.Client a = hub.attach();
        LiveLoadHub.Client b = hub.attach();
        assertTrue(hub.subscribed());
        assertTrue(LoadMetricsBus.hasListeners());
        assertEquals(2, hub.clients());
        a.close();
        a.close();   // idempotent: one client never detaches twice
        assertEquals(1, hub.clients());
        assertTrue(hub.subscribed());
        b.close();
        assertFalse(hub.subscribed());
        assertEquals(0, hub.clients());
    }

    @Test
    void theSubscriptionLingersAcrossAReconnect() throws Exception {
        LiveLoadHub hub = new LiveLoadHub(10, 150);
        hub.attach().close();
        assertTrue(hub.subscribed(), "kept for the linger time");
        LiveLoadHub.Client again = hub.attach();   // the EventSource reconnects
        Thread.sleep(300);
        assertTrue(hub.subscribed(), "a reconnect cancels the pending unsubscribe");
        again.close();
        long until = System.currentTimeMillis() + 3000;
        while (hub.subscribed() && System.currentTimeMillis() < until) Thread.sleep(20);
        assertFalse(hub.subscribed(), "dropped once the linger time passed with no view");
    }

    @Test
    void theRingKeepsTheNewestFramesInOrder() {
        LiveLoadHub hub = new LiveLoadHub(3, 0);
        for (int i = 1; i <= 5; i++) hub.onSnapshot(running(i * 1000L));
        hub.onSnapshot(new MetricSnapshot(1, MetricSnapshot.FINAL, List.of()));   // no case points: skipped
        assertEquals(5, hub.lastSeq());
        assertEquals(1, hub.skipped());
        List<Map<String, Object>> all = hub.since(0);
        assertEquals(3, all.size());
        assertEquals(3L, all.get(0).get("seq"));
        assertEquals(5L, all.get(2).get("seq"));
        assertEquals(1, hub.since(4).size());
        assertTrue(hub.since(5).isEmpty());
        hub.clear();
        assertTrue(hub.since(0).isEmpty());
        hub.onSnapshot(running(9000));
        assertEquals(6L, hub.since(0).get(0).get("seq"), "numbers never repeat");
    }

    @Test
    void awaitWakesOnANewFrameAndTimesOutQuietly() throws Exception {
        LiveLoadHub hub = new LiveLoadHub(10, 0);
        long t0 = System.nanoTime();
        assertTrue(hub.await(0, 80).isEmpty());
        assertTrue((System.nanoTime() - t0) / 1_000_000 >= 60, "waited");
        Thread feeder = new Thread(() -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                return;
            }
            hub.onSnapshot(running(1));
        });
        feeder.start();
        List<Map<String, Object>> got = hub.await(0, 5000);
        feeder.join();
        assertEquals(1, got.size());
    }

    /**
     * End to end over the real Δ170 path: the hub's bus subscription turns sampling on, the session's worker and
     * listener threads deliver the frames, and the final frame carries the PerfSummary numbers unchanged.
     */
    @Test
    void framesComeFromTheDelta170StreamAndTheFinalEqualsTheSummary() throws Exception {
        LiveLoadHub hub = new LiveLoadHub(100, 0);
        long before = hub.lastSeq();
        Map<String, Object> sum = LiveLoadFramesTest.vegetaSummary();
        List<Map<String, Object>> rs = new ArrayList<Map<String, Object>>();
        rs.add(sum);
        try (@SuppressWarnings("unused") LiveLoadHub.Client c = hub.attach()) {
            List<String> logs = new ArrayList<String>();
            LoadMetrics.Session s = LoadMetrics.begin(null, loadCase(), NO_NETWORK, System::currentTimeMillis, k -> null, logs::add);
            assertTrue(s.isActive(), "a live view alone turns sampling on");
            Map<String, Object> start = null;
            long until0 = System.currentTimeMillis() + 5000;
            while (start == null && System.currentTimeMillis() < until0) {
                for (Map<String, Object> f : hub.await(before, 200)) if ("running".equals(f.get("phase"))) start = f;
            }
            assertNotNull(start, "the start sample reaches the view while the engine runs");
            s.end(rs);
            Map<String, Object> fin = null;
            long until = System.currentTimeMillis() + 5000;
            while (fin == null && System.currentTimeMillis() < until) {
                for (Map<String, Object> f : hub.await(before, 200)) if (Boolean.TRUE.equals(f.get("final"))) fin = f;
            }
            assertNotNull(fin, "final frame delivered");
            List<Map<String, Object>> frames = hub.since(before);
            assertEquals("running", frames.get(0).get("phase"), "the start sample comes first");
            assertEquals(8L, frames.get(0).get("users"));
            assertEquals(100d, frames.get(0).get("targetRps"));
            assertEquals("GET /orders", fin.get("endpoint"), "the query string (and its token) never reaches a frame");
            @SuppressWarnings("unchecked")
            Map<String, Object> r = ((List<Map<String, Object>>) fin.get("results")).get(0);
            assertEquals(((Number) sum.get("total_requests")).longValue(), r.get("requests"));
            assertEquals(((Number) sum.get("rps")).doubleValue(), r.get("rps"));
            assertEquals(((Number) sum.get("lat_p99_ms")).doubleValue(), r.get("p99Ms"));
            assertEquals(((Number) sum.get("non_2xx")).longValue(), r.get("httpErrors"));
            assertTrue(logs.isEmpty(), String.valueOf(logs));
        }
        assertFalse(hub.subscribed());
    }
}
