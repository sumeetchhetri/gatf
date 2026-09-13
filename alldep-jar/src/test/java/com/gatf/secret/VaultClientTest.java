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
package com.gatf.secret;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ174 (R2): Vault KV v2 through a fake Vault server: token and AppRole auth, errors, and the run-start check. */
class VaultClientTest {

    final Map<String, String> env = new HashMap<>();

    @TempDir
    Path dir;

    @BeforeEach
    void setUp() {
        Redactor.clear();
        Secrets.reset(env::get, dir);
    }

    @AfterEach
    void tearDown() {
        Redactor.clear();
        Secrets.reset(null, null);
    }

    @Test
    void tokenAuthReadsKvV2AndRegistersEveryField() throws Exception {
        try (FakeVault v = new FakeVault()) {
            env.put("VAULT_ADDR", v.addr() + "/");
            env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
            env.put("VAULT_NAMESPACE", "team-a");
            assertEquals(FakeVault.PASSWORD, Secrets.resolve("vault:kv/apps/shop#password"));
            assertEquals("5432", Secrets.resolve("vault:kv/apps/shop#port"));
            assertEquals(List.of("GET /v1/kv/data/apps/shop"), v.requests, "one read per secret path (cached)");
            assertEquals(FakeVault.ROOT_TOKEN, v.lastHeaders.get("x-vault-token"));
            assertEquals("team-a", v.lastHeaders.get("x-vault-namespace"));
            // the field not asked for and the token are masked too
            String m = Redactor.mask(FakeVault.API_KEY + " " + FakeVault.ROOT_TOKEN + " " + FakeVault.PASSWORD);
            assertEquals("*** *** ***", m);
        }
    }

    @Test
    void appRoleLogsInThenReads() throws Exception {
        try (FakeVault v = new FakeVault()) {
            env.put("VAULT_ADDR", v.addr());
            env.put("VAULT_ROLE_ID", FakeVault.ROLE_ID);
            env.put("VAULT_SECRET_ID", FakeVault.SECRET_ID);
            assertEquals(FakeVault.PASSWORD, Secrets.resolve("vault:kv/apps/shop#password"));
            assertEquals(List.of("POST /v1/auth/approle/login", "GET /v1/kv/data/apps/shop"), v.requests);
            assertEquals(FakeVault.APPROLE_TOKEN, v.lastHeaders.get("x-vault-token"));
            assertEquals("*** *** ***", Redactor.mask(FakeVault.ROLE_ID + " " + FakeVault.SECRET_ID + " " + FakeVault.APPROLE_TOKEN));
        }
    }

    @Test
    void errorsNameTheRefNeverAValue() throws Exception {
        try (FakeVault v = new FakeVault()) {
            env.put("VAULT_ADDR", v.addr());
            env.put("VAULT_TOKEN", "hvs.WRONG-token-0123456789");
            SecretException e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
            assertTrue(e.getMessage().contains("403"), e.getMessage());
            assertFalse(e.getMessage().contains("WRONG"), e.getMessage());
            env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
            Secrets.reset(env::get, dir);
            e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/none#password"));
            assertTrue(e.getMessage().contains("not found"), e.getMessage());
            e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#nofield"));
            assertTrue(e.getMessage().contains("no field 'nofield'"), e.getMessage());
            assertFalse(e.getMessage().contains(FakeVault.PASSWORD));
            env.remove("VAULT_TOKEN");
            Secrets.reset(env::get, dir);
            e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
            assertTrue(e.getMessage().contains("VAULT_TOKEN, or VAULT_ROLE_ID and VAULT_SECRET_ID"), e.getMessage());
            env.put("VAULT_ROLE_ID", FakeVault.ROLE_ID);
            env.put("VAULT_SECRET_ID", "bad-secret-id-000000000000");
            Secrets.reset(env::get, dir);
            e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
            assertTrue(e.getMessage().contains("AppRole login failed"), e.getMessage());
            assertFalse(e.getMessage().contains("bad-secret-id"), e.getMessage());
        }
    }

    @Test
    void missingAddrFailsClearly() {
        env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
        SecretException e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
        assertTrue(e.getMessage().contains("VAULT_ADDR is not set"), e.getMessage());
    }

    /** Accept: Vault is unreachable, so the run stops before any test with a clear message. */
    @Test
    void unreachableVaultStopsTheRunBeforeAnyTest() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) { port = s.getLocalPort(); } // closed: nothing listens
        env.put("VAULT_ADDR", "http://127.0.0.1:" + port);
        env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
        Files.createDirectories(dir.resolve("tests"));
        Files.write(dir.resolve("tests/login.sel"), "type ${secret:vault:kv/apps/shop#password} id@pw\n".getBytes(StandardCharsets.UTF_8));
        long t0 = System.nanoTime();
        SecretException e = assertThrows(SecretException.class, () -> SecretPreflight.run(null, dir.toFile(), new File(dir.toFile(), "out"), true));
        assertTrue(e.getMessage().startsWith("Secret refs could not be resolved, so no test was run: "), e.getMessage());
        assertTrue(e.getMessage().contains("Vault is unreachable at http://127.0.0.1:" + port), e.getMessage());
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 15_000, "fails within the connect timeout");
    }

    /** Verifier minor: user info in VAULT_ADDR never reaches a message. */
    @Test
    void userInfoIsDroppedFromMessages() {
        assertEquals("https://vault:8200", VaultClient.shown("https://user:pa55@vault:8200"));
        assertEquals("http://h/x@y", VaultClient.shown("http://h/x@y"));
        assertEquals("vault:8200", VaultClient.shown("u:pw@vault:8200"));
        env.put("VAULT_ADDR", "http://user:hunter2 pw@127.0.0.1:1");
        env.put("VAULT_TOKEN", FakeVault.ROOT_TOKEN);
        SecretException e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
        assertEquals("VAULT_ADDR is not a valid URL", e.getMessage());
        // round 3: a raw @ in the password
        Secrets.reset(env::get, dir);
        env.put("VAULT_ADDR", "http://u:p@ss@127.0.0.1:1");
        e = assertThrows(SecretException.class, () -> Secrets.resolve("vault:kv/apps/shop#password"));
        assertFalse(e.getMessage().contains("p@ss") || e.getMessage().contains("u:p"), e.getMessage());
        assertEquals("http://127.0.0.1:1", VaultClient.shown("http://u:p@ss@127.0.0.1:1"));
        assertEquals("x ***@ y", Redactor.mask("x u:p@ss@ y"));
    }
}
