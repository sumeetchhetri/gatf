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
package com.gatf.order;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.Future;
import java.util.concurrent.Executors;
import java.util.concurrent.ExecutorService;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.esotericsoftware.kryo.io.Input;
import com.esotericsoftware.kryo.io.Output;

/** Δ236: two simulated nodes talk to one coordinator lease table over loopback sockets with Kryo framing, as on the real connection. */
class LeaseWireTest {

    static final int REQ = 8, RES = 9;
    private final List<Thread> servers = new ArrayList<Thread>();
    private final List<LeaseWire.Client> clients = new ArrayList<LeaseWire.Client>();
    private final List<Socket> sockets = new ArrayList<Socket>();

    @AfterEach
    void stop() {
        for (LeaseWire.Client c : clients) c.close();
        for (Thread t : servers) t.interrupt();
        for (Socket k : sockets) {
            try { k.close(); } catch (IOException e) { /* closing */ }
        }
        try { if (server != null) server.close(); } catch (IOException e) { /* closing */ }
        System.clearProperty("gatf.lock.leaseSeconds");
    }

    private ServerSocket server;

    /** A node connection over loopback TCP: the coordinator thread serves LEASE_REQ until the socket ends, then drops the holder. */
    private Socket[] pair() throws IOException {
        if (server == null) server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Socket nodeSide = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
        Socket coordSide = server.accept();
        return new Socket[] { nodeSide, coordSide };
    }

    private Thread serve(Socket coordSide, String holder, LeaseTable table, CountDownLatch dropped) throws IOException {
        Input cin = new Input(coordSide.getInputStream(), 64);
        Output cout = new Output(coordSide.getOutputStream(), 64);
        Thread t = new Thread(() -> {
            try {
                while (true) {
                    int cmd = cin.readInt();
                    if (cmd != REQ) throw new IllegalStateException("unexpected " + cmd);
                    LeaseWire.serve(cin, cout, RES, holder, table);
                }
            } catch (RuntimeException e) {
                table.dropHolder(holder);   // what the coordinator does when the connection closes
                if (dropped != null) dropped.countDown();
            }
        });
        t.setDaemon(true);
        t.start();
        servers.add(t);
        return t;
    }

    private LeaseWire.Client node(String holder, LeaseTable table) throws IOException {
        Socket[] p = pair();
        sockets.add(p[0]);
        sockets.add(p[1]);
        serve(p[1], holder, table, null);
        LeaseWire.Client c = new LeaseWire.Client(new Input(p[0].getInputStream(), 64), new Output(p[0].getOutputStream(), 64), REQ, RES, null).pollMax(20);
        clients.add(c);
        return c;
    }

    @Test
    void twoNodesNeverHoldTheSameNameAtOnce() throws Exception {
        LeaseTable table = new LeaseTable();
        LeaseWire.Client n1 = node("n1", table), n2 = node("n2", table);
        List<long[]> spans = Collections.synchronizedList(new ArrayList<long[]>());
        CountDownLatch go = new CountDownLatch(1);
        List<Thread> ts = new ArrayList<Thread>();
        for (LeaseWire.Client c : new LeaseWire.Client[] { n1, n2, n1, n2 }) {
            Thread t = new Thread(() -> {
                try {
                    go.await();
                    synchronized (c) {   // one locked test at a time per node, as TestLocks' local lock guarantees
                        c.acquire("db");
                        long s = System.nanoTime();
                        Thread.sleep(30);
                        spans.add(new long[] { s, System.nanoTime() });
                        c.release("db");
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            t.start();
            ts.add(t);
        }
        go.countDown();
        for (Thread t : ts) t.join(20_000);
        assertThat(spans).hasSize(4);
        spans.sort((a, b) -> Long.compare(a[0], b[0]));
        for (int i = 1; i < spans.size(); i++) assertThat(spans.get(i)[0]).isGreaterThanOrEqualTo(spans.get(i - 1)[1]);
    }

    @Test
    void aDeadNodesLeasesAreDroppedWhenItsConnectionCloses() throws Exception {
        LeaseTable table = new LeaseTable();
        Socket[] p = pair();
        sockets.add(p[1]);
        CountDownLatch dropped = new CountDownLatch(1);
        serve(p[1], "dead", table, dropped);
        LeaseWire.Client dead = new LeaseWire.Client(new Input(p[0].getInputStream(), 64), new Output(p[0].getOutputStream(), 64), REQ, RES, null);
        dead.acquire("db");
        assertThat(table.holder("db", System.currentTimeMillis())).isEqualTo("dead");
        p[0].close();   // the node dies holding the lease
        assertThat(dropped.await(10, TimeUnit.SECONDS)).isTrue();
        LeaseWire.Client alive = node("alive", table);
        alive.acquire("db");
        assertThat(table.holder("db", System.currentTimeMillis())).isEqualTo("alive");
    }

    @Test
    void heldLeasesAreRenewed() throws Exception {
        System.setProperty("gatf.lock.leaseSeconds", "5");   // 5 s ttl, renewed every ~1.7 s
        LeaseTable table = new LeaseTable();
        LeaseWire.Client c = node("n1", table);
        c.acquire("db");
        long t0 = System.currentTimeMillis();
        Thread.sleep(2500);
        assertThat(table.holder("db", t0 + 5500)).as("renewed past the first ttl").isEqualTo("n1");
        c.release("db");
        assertThat(table.holder("db", System.currentTimeMillis())).isNull();
    }

    @Test
    void badNamesAreRefusedByTheCoordinator() throws Exception {
        LeaseTable table = new LeaseTable();
        PipedOutputStream toCoord = new PipedOutputStream();
        PipedInputStream coordIn = new PipedInputStream(toCoord, 4096);
        PipedOutputStream toNode = new PipedOutputStream();
        PipedInputStream nodeIn = new PipedInputStream(toNode, 4096);
        Output nodeOut = new Output(toCoord, 64);
        Input nodeIn2 = new Input(nodeIn, 64);
        nodeOut.writeInt(REQ);
        nodeOut.writeInt(LeaseWire.TRY);
        nodeOut.writeString("../etc");
        nodeOut.flush();
        Input cin = new Input(coordIn, 64);
        assertThat(cin.readInt()).isEqualTo(REQ);
        LeaseWire.serve(cin, new Output(toNode, 64), RES, "n", table);
        assertThat(nodeIn2.readInt()).isEqualTo(RES);
        assertThat(nodeIn2.readBoolean()).isFalse();
        assertThat(table.holder("../etc", 0)).isNull();
    }

    /** From the blind verifier (Δ236 round 1): one node Client shared by 32 virtual threads asking for 8 different names at once: frames must never interleave. */
    @Test
    void manyVirtualThreadsShareOneNodeConnection() throws Exception {
        if (server == null) server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        Socket node = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort());
        Socket coord = server.accept();
        sockets.add(node);
        sockets.add(coord);
        LeaseTable table = new LeaseTable();
        Input cin = new Input(coord.getInputStream(), 16);
        Output cout = new Output(coord.getOutputStream(), 16);
        Thread srv = new Thread(() -> {
            try {
                while (true) {
                    int c = cin.readInt();
                    if (c != 8) throw new IllegalStateException("desync " + c);
                    LeaseWire.serve(cin, cout, 9, "n1", table);
                }
            } catch (RuntimeException e) { /* closed */ }
        });
        srv.setDaemon(true);
        srv.start();
        LeaseWire.Client client = new LeaseWire.Client(new Input(node.getInputStream(), 16), new Output(node.getOutputStream(), 16), 8, 9, null).pollMax(5);
        TestLocks.Lease prev = TestLocks.useLease(client);
        AtomicInteger[] inside = new AtomicInteger[8];
        for (int i = 0; i < 8; i++) inside[i] = new AtomicInteger();
        AtomicInteger maxInside = new AtomicInteger();
        try (ExecutorService vt = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> fs = new ArrayList<Future<?>>();
            for (int i = 0; i < 32; i++) {
                final int k = i % 8;
                fs.add(vt.submit(() -> {
                    for (int r = 0; r < 5; r++) {
                        try (TestLocks.Held h = TestLocks.acquire(Arrays.asList("adv-vt-" + k), "vt")) {
                            maxInside.accumulateAndGet(inside[k].incrementAndGet(), Math::max);
                            Thread.sleep(2);
                            inside[k].decrementAndGet();
                        }
                    }
                    return null;
                }));
            }
            for (Future<?> f : fs) f.get(60, TimeUnit.SECONDS);
        } finally {
            TestLocks.useLease(prev);
            client.close();
        }
        assertThat(maxInside.get()).isEqualTo(1);
        for (int i = 0; i < 8; i++) assertThat(table.holder("adv-vt-" + i, System.currentTimeMillis())).isNull();
        assertThat(srv.isAlive()).as("coordinator never saw a desynced frame").isTrue();
    }
}
