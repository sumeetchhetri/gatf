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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

/** 6.0: goto/refresh wait for document.readyState without the old fixed one-second sleep. */
class WaitForReadyTest {

    @Test
    void anAlreadyCompletePageReturnsAtOnce() {
        long t0 = System.nanoTime();
        assertTrue(SeleniumTest.awaitReadyState(() -> "complete", 60_000L, 50L));
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 200, "no fixed sleep before the first check");
    }

    @Test
    void aLoadingPageIsPolledUntilComplete() {
        AtomicInteger n = new AtomicInteger();
        long t0 = System.nanoTime();
        assertTrue(SeleniumTest.awaitReadyState(() -> n.incrementAndGet() < 4 ? "loading" : "complete", 60_000L, 10L));
        assertTrue(n.get() == 4);
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 1000);
    }

    @Test
    void theCapStopsWaitingAndANullStatusIsNotComplete() {
        assertFalse(SeleniumTest.awaitReadyState(() -> null, 120L, 10L));
        assertFalse(SeleniumTest.awaitReadyState(() -> "interactive", 120L, 10L));
    }
}
