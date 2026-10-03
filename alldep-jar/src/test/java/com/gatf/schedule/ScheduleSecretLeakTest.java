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
package com.gatf.schedule;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

import org.junit.jupiter.api.io.TempDir;

/** Δ174b leak test, schedules seam: {@code ${secret:…}} webhook secrets resolve through com.gatf.secret and never reach schedule output. */
class ScheduleSecretLeakTest {

    static final String V = "lk174b-schedule-Ks4Nv7Pe2Dx8";
    static final String F = "lk174b-schedfile-Za9Qm3Rt6Yu1";

    @TempDir
    Path root;

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void secretRefResolvesAndNeverAppearsInScheduleMessages() throws IOException {
        SecretFixture.env("LK174B_HOOK", V);
        assertTrue(SecretRef.isReference("${secret:LK174B_HOOK}"));
        assertTrue(SecretRef.isReference("${secret:vault:kv/app#hook}"));
        assertFalse(SecretRef.isReference("${secret:}"));
        assertFalse(SecretRef.isReference("x ${secret:LK174B_HOOK}"));
        assertEquals(V, SecretRef.resolve("${secret:LK174B_HOOK}", root.toFile(), Map.of()));
        String m = ScheduleRedactor.mask("webhook nightly signed with " + V + " rejected");
        assertFalse(SecretFixture.leaks(m, V), m);

        Files.createDirectories(root.resolve("secrets"));
        Files.write(root.resolve("secrets/hook"), (F + "\n").getBytes(StandardCharsets.UTF_8));
        assertEquals(F, SecretRef.resolve("${secret:file:secrets/hook}", root.toFile(), Map.of()), "relative to the schedules root");
        String m2 = ScheduleRedactor.mask("detail " + F);
        assertFalse(SecretFixture.leaks(m2, F), m2);
    }

    @Test
    void historyMasksAResolvedValueTheSchedulerNeverSaw() {
        String v = SecretFixture.resolve("LK174B_ELSEWHERE", V);   // not registered with ScheduleRedactor
        String m = ScheduleRedactor.mask("run failed: " + v);
        assertFalse(SecretFixture.leaks(m, V), m);
    }

    @Test
    void unresolvableRefFailsWithoutAValue() {
        SecretFixture.env("LK174B_SHORT", "short-value");
        IOException e = assertThrows(IOException.class, () -> SecretRef.resolve("${secret:LK174B_UNSET}", new File("."), Map.of()));
        assertTrue(e.getMessage().contains("LK174B_UNSET"), e.getMessage());
        IOException s = assertThrows(IOException.class, () -> SecretRef.resolve("${secret:LK174B_SHORT}", new File("."), Map.of()));
        assertTrue(s.getMessage().contains("shorter than 16"), s.getMessage());
        assertFalse(s.getMessage().contains("short-value"), s.getMessage());
    }
}
