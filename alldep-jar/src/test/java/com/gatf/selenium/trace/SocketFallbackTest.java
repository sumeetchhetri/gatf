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
package com.gatf.selenium.trace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.SessionNotCreatedException;
import org.openqa.selenium.WebDriverException;

/** Δ212 m6: a session refused because of the webSocketUrl GATF added is retried once without it. */
class SocketFallbackTest {

    private static Supplier<String> failing(AtomicInteger calls, int failures, RuntimeException e) {
        return () -> {
            if (calls.incrementAndGet() <= failures) throw e;
            return "session-" + calls.get();
        };
    }

    @Test
    void aWorkingSessionIsNeverRetried() {
        AtomicInteger calls = new AtomicInteger();
        List<String> log = new ArrayList<>();
        AtomicInteger strips = new AtomicInteger();
        assertThat(SocketFallback.create(failing(calls, 0, null), true, strips::incrementAndGet, log::add)).isEqualTo("session-1");
        assertThat(strips.get()).isZero();
        assertThat(log).isEmpty();
    }

    @Test
    void aRefusedSessionIsRetriedOnceWithoutTheSocketAndWarnsOnce() {
        AtomicInteger calls = new AtomicInteger();
        List<String> log = new ArrayList<>();
        AtomicInteger strips = new AtomicInteger();
        RuntimeException refused = new SessionNotCreatedException("invalid argument: unrecognized capability: webSocketUrl\nBuild info: ...");
        assertThat(SocketFallback.create(failing(calls, 1, refused), true, strips::incrementAndGet, log::add)).isEqualTo("session-2");
        assertThat(calls.get()).isEqualTo(2);
        assertThat(strips.get()).isEqualTo(1);
        assertThat(log).hasSize(1);
        assertThat(log.get(0)).startsWith(SocketFallback.WARNING).contains("unrecognized capability: webSocketUrl").doesNotContain("Build info");
    }

    @Test
    void aGridRefusalWrappedInAWebDriverExceptionCountsToo() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeException wrapped = new WebDriverException("boom", new RuntimeException("Could not start a new session. Response code 500."));
        assertThat(SocketFallback.create(failing(calls, 1, wrapped), true, () -> { }, null)).isEqualTo("session-2");
        assertThat(SocketFallback.sessionRefused(new IllegalStateException("no such element"))).isFalse();
    }

    @Test
    void aSocketTheUserAskedForIsNeverRemoved() {
        AtomicInteger calls = new AtomicInteger();
        AtomicInteger strips = new AtomicInteger();
        RuntimeException refused = new SessionNotCreatedException("session not created");
        assertThatThrownBy(() -> SocketFallback.create(failing(calls, 1, refused), false, strips::incrementAndGet, null)).isSameAs(refused);
        assertThat(calls.get()).isEqualTo(1);
        assertThat(strips.get()).isZero();
    }

    @Test
    void otherFailuresAreNotRetried() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeException other = new IllegalArgumentException("Invalid SELENIUM_REMOTE_URL: x");
        assertThatThrownBy(() -> SocketFallback.create(failing(calls, 1, other), true, () -> { }, null)).isSameAs(other);
        assertThat(calls.get()).isEqualTo(1);
    }

    @Test
    void aFailedRetryThrowsItsOwnErrorWithTheFirstSuppressed() {
        AtomicInteger calls = new AtomicInteger();
        RuntimeException refused = new SessionNotCreatedException("session not created: unrecognized capability webSocketUrl");
        RuntimeException exited = new SessionNotCreatedException("session not created: Chrome instance exited");
        Supplier<String> both = () -> { throw calls.incrementAndGet() == 1 ? refused : exited; };
        assertThatThrownBy(() -> SocketFallback.create(both, true, () -> { }, null)).isSameAs(exited);
        assertThat(exited.getSuppressed()).containsExactly(refused);
        assertThat(calls.get()).isEqualTo(2);
    }
}
