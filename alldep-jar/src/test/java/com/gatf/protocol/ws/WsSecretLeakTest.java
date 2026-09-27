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
package com.gatf.protocol.ws;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.Collections;

/** Δ174b leak test, WebSocket / SSE seam: a resolved {@code ${secret:…}} value never reaches a transcript, report, trace or log. */
class WsSecretLeakTest {

    static final String V = "lk174b-ws-Gn3Vr8Cj5Pm2";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInWsOutput() {
        String v = SecretFixture.resolve("LK174B_WS", V);
        String[] outs = {
            SecretMask.text("{\"tenant\":\"" + v + "\"}"),
            SecretMask.header("X-Tenant", v),
            SecretMask.url("wss://stream.example.com/t/" + v + "?page=" + v),
            SecretMask.redact("frame " + v, Collections.<String>emptyList()),
        };
        for (String o : outs) {
            assertFalse(SecretFixture.leaks(o, V), o);
            assertTrue(o.contains("***"), o);
        }
    }
}
