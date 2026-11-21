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

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class LeaseTableTest {

    @Test
    void oneHolderAtATimeUntilReleased() {
        LeaseTable t = new LeaseTable();
        assertThat(t.tryAcquire("db", "n1", 0, 1000)).isTrue();
        assertThat(t.tryAcquire("db", "n2", 10, 1000)).isFalse();
        assertThat(t.tryAcquire("db", "n1", 10, 1000)).as("the holder re-takes its own").isTrue();
        assertThat(t.release("db", "n2")).isFalse();
        assertThat(t.release("db", "n1")).isTrue();
        assertThat(t.tryAcquire("db", "n2", 20, 1000)).isTrue();
        assertThat(t.holder("db", 20)).isEqualTo("n2");
    }

    @Test
    void anUnrenewedLeaseExpiresAndARenewedOneDoesNot() {
        LeaseTable t = new LeaseTable();
        t.tryAcquire("db", "n1", 0, 100);
        assertThat(t.renew("db", "n1", 90, 100)).isTrue();
        assertThat(t.tryAcquire("db", "n2", 150, 100)).as("renewed at 90, so live until 190").isFalse();
        assertThat(t.tryAcquire("db", "n2", 191, 100)).as("expired: a hung holder loses it").isTrue();
        assertThat(t.renew("db", "n1", 200, 100)).as("n1 learns it lost the lease").isFalse();
        assertThat(t.holder("db", 201)).isEqualTo("n2");
        assertThat(t.holder("db", 200)).isEqualTo("n2");
    }

    @Test
    void renewNeverGrantsALease() {
        LeaseTable t = new LeaseTable();
        assertThat(t.renew("db", "n1", 0, 100)).isFalse();
        assertThat(t.holder("db", 1)).isNull();
        t.tryAcquire("db", "n1", 0, 100);
        t.release("db", "n1");
        assertThat(t.renew("db", "n1", 10, 100)).as("a renewal racing a release").isFalse();
        assertThat(t.holder("db", 11)).as("no phantom lease").isNull();
    }

    @Test
    void aClosedConnectionDropsAllItsLeases() {
        LeaseTable t = new LeaseTable();
        t.tryAcquire("a", "n1", 0, 0);
        t.tryAcquire("b", "n1", 0, 0);
        t.tryAcquire("c", "n2", 0, 0);
        assertThat(t.dropHolder("n1")).isEqualTo(2);
        assertThat(t.holder("a", 1)).isNull();
        assertThat(t.holder("c", Long.MAX_VALUE - 1)).as("ttl 0 never expires").isEqualTo("n2");
    }

    @Test
    void inProcessLeaseWaitsForAnotherHolder() throws Exception {
        LeaseTable t = new LeaseTable();
        AtomicLong clock = new AtomicLong();
        t.tryAcquire("db", "node-1", 0, 0);
        Thread releaser = new Thread(() -> {
            try {
                Thread.sleep(60);
            } catch (InterruptedException e) {
                return;
            }
            t.release("db", "node-1");
        });
        releaser.start();
        long start = System.nanoTime();
        t.inProcess("local", clock::get).acquire("db");
        assertThat(System.nanoTime() - start).isGreaterThanOrEqualTo(50_000_000L);
        assertThat(t.holder("db", 0)).isEqualTo("local");
        releaser.join();
    }
}
