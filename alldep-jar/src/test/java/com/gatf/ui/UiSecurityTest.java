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
package com.gatf.ui;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** Δ188: the pure Host / Origin / CORS / HMAC rules behind every ui/* endpoint. */
class UiSecurityTest {

    static final UiSecurity.Policy LOOP = UiSecurity.Policy.forBind("127.0.0.1", null, null, null);

    static UiSecurity.Decision chk(UiSecurity.Policy p, String method, String host, String origin, String referer, String site) {
        return UiSecurity.check(p, method, host, origin, referer, site);
    }

    // ---- Host rule (DNS rebinding) ----

    @Test
    void loopbackHostsPass() {
        for (String h : new String[] {"127.0.0.1:9080", "localhost:9080", "LOCALHOST", "[::1]:9080", "127.0.0.2", "app.localhost:9080", "localhost.:9080"}) {
            assertThat(chk(LOOP, "GET", h, null, null, null).allowed()).as(h).isTrue();
        }
    }

    @Test
    void reboundHostIsRefusedOnLoopbackBind() {
        UiSecurity.Decision d = chk(LOOP, "GET", "attacker.example:9080", null, null, null);
        assertThat(d.status).isEqualTo(403);
        assertThat(chk(LOOP, "POST", "127.0.0.1.attacker.example", null, null, null).status).isEqualTo(403);
        assertThat(chk(LOOP, "GET", "localhost@evil", null, null, null).status).isEqualTo(400);
        assertThat(chk(LOOP, "GET", null, null, null, null).status).isEqualTo(400);
        assertThat(chk(LOOP, "GET", "", null, null, null).status).isEqualTo(400);
    }

    @Test
    void malformedHostsAreRejected() {
        for (String h : new String[] {"127.0.0.1:9080.evil.com", "127.0.0.1:abc", "127.0.0.1:123456", "::1", "[::1", "[::1]x",
                "127.0.0.1:", "a b", "[]:80", ":9080", "localhost:9080:1"}) {
            assertThat(chk(LOOP, "GET", h, null, null, null).status).as(h).isEqualTo(400);
        }
    }

    @Test
    void ipLiteralHostRuleForAnonymousNonLoopback() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("0.0.0.0", "gatf.lan", null, null).withHostRuleForIpLiterals();
        assertThat(chk(p, "GET", "10.0.0.7:9080", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "[fe80::1]:9080", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "gatf.lan:9080", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "localhost:9080", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "rebind.attacker.example:9080", null, null, null).status).isEqualTo(403);
        assertThat(chk(p, "GET", "10.0.0.7.nip.io", null, null, null).status).isEqualTo(403);
    }

    @Test
    void allowListedHostPasses() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("127.0.0.1", "gatf.internal, Box.Lan", null, null);
        assertThat(chk(p, "GET", "gatf.internal:9080", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "box.lan", null, null, null).allowed()).isTrue();
        assertThat(chk(p, "GET", "other.lan", null, null, null).allowed()).isFalse();
    }

    @Test
    void nonLoopbackBindDoesNotCheckHost() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("0.0.0.0", null, null, null);
        assertThat(chk(p, "GET", "build-box.corp:9080", null, null, null).allowed()).isTrue();
    }

    // ---- Origin rule (CSRF / drive-by) ----

    @Test
    void sameOriginPasses() {
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "http://127.0.0.1:9080", null, "same-origin").allowed()).isTrue();
        assertThat(chk(LOOP, "PUT", "localhost:9080", "http://localhost:9080", "http://localhost:9080/app/", null).allowed()).isTrue();
        assertThat(chk(LOOP, "POST", "localhost", "http://localhost:80", null, null).allowed()).isTrue();
        UiSecurity.Decision d = chk(LOOP, "POST", "127.0.0.1:9080", "http://127.0.0.1:9080", null, null);
        assertThat(d.allowOrigin).as("same-origin needs no CORS header").isNull();
    }

    @Test
    void crossOriginIsRefusedOnEveryMethod() {
        for (String m : new String[] {"GET", "POST", "PUT", "DELETE", "OPTIONS"}) {
            assertThat(chk(LOOP, m, "127.0.0.1:9080", "https://evil.example", null, "cross-site").status).as(m).isEqualTo(403);
        }
        // another local port is a different origin (and the same "site")
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "http://127.0.0.1:3000", null, "same-site").status).isEqualTo(403);
        // localhost vs 127.0.0.1 are different origins
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "http://localhost:9080", null, null).status).isEqualTo(403);
    }

    @Test
    void nullAndOpaqueOriginsAreRefused() {
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "null", null, null).status).isEqualTo(403);
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "file://", null, null).status).isEqualTo(403);
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", "vscode-webview://abc", null, null).status).isEqualTo(403);
    }

    @Test
    void noOriginButCrossSiteFetchMetadataIsRefused() {
        // <img src> / no-cors GET / cross-site navigation: browsers send no Origin on GET
        assertThat(chk(LOOP, "GET", "127.0.0.1:9080", null, null, "cross-site").status).isEqualTo(403);
        assertThat(chk(LOOP, "GET", "127.0.0.1:9080", null, null, "same-site").status).isEqualTo(403);
        assertThat(chk(LOOP, "GET", "127.0.0.1:9080", null, null, "none").allowed()).isTrue();
        assertThat(chk(LOOP, "GET", "127.0.0.1:9080", null, null, "same-origin").allowed()).isTrue();
    }

    @Test
    void crossOriginRefererIsRefusedWithoutOrigin() {
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", null, "https://evil.example/page", null).status).isEqualTo(403);
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", null, "http://127.0.0.1:9080/app/x", null).allowed()).isTrue();
    }

    @Test
    void nonBrowserClientsPass() {
        assertThat(chk(LOOP, "POST", "127.0.0.1:9080", null, null, null).allowed()).isTrue();
    }

    // ---- CORS ----

    @Test
    void allowListedOriginGetsExactCorsHeaderNeverWildcard() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("127.0.0.1", null, "http://localhost:5173/", null);
        UiSecurity.Decision d = chk(p, "POST", "127.0.0.1:9080", "http://localhost:5173", null, "same-site");
        assertThat(d.allowed()).isTrue();
        assertThat(d.allowOrigin).isEqualTo("http://localhost:5173");
        assertThat(chk(p, "POST", "127.0.0.1:9080", "http://localhost:5174", null, null).allowed()).isFalse();
    }

    @Test
    void corsDisabledSendsNoHeaderButStillChecksOrigin() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("127.0.0.1", null, "http://localhost:5173", "false");
        UiSecurity.Decision d = chk(p, "GET", "127.0.0.1:9080", "http://localhost:5173", null, null);
        assertThat(d.allowed()).isTrue();
        assertThat(d.allowOrigin).isNull();
        assertThat(chk(p, "GET", "127.0.0.1:9080", "https://evil.example", null, null).allowed()).isFalse();
    }

    @Test
    void explicitWildcardIsTheOnlyWayBackToAnyOrigin() {
        UiSecurity.Policy p = UiSecurity.Policy.forBind("127.0.0.1", null, "*", null);
        assertThat(p.corsAllowsAnyOrigin()).isTrue();
        UiSecurity.Decision d = chk(p, "POST", "127.0.0.1:9080", "https://evil.example", null, null);
        assertThat(d.allowed()).isTrue();
        assertThat(d.allowOrigin).isEqualTo("*");
        assertThat(LOOP.corsAllowsAnyOrigin()).isFalse();
    }

    // ---- helpers ----

    @Test
    void loopbackClassification() {
        assertThat(UiSecurity.isLoopbackHost("127.0.0.1")).isTrue();
        assertThat(UiSecurity.isLoopbackHost("localhost")).isTrue();
        assertThat(UiSecurity.isLoopbackHost("::1")).isTrue();
        assertThat(UiSecurity.isLoopbackHost("[::1]")).isTrue();
        assertThat(UiSecurity.isLoopbackHost("0.0.0.0")).isFalse();
        assertThat(UiSecurity.isLoopbackHost("::")).isFalse();
        assertThat(UiSecurity.isLoopbackHost("192.168.1.5")).isFalse();
        assertThat(UiSecurity.isLoopbackHost("127.0.0.1.nip.io")).isFalse();
        assertThat(UiSecurity.isLoopbackHost("localhost.evil.com")).isFalse();
    }

    @Test
    void constantTimeEqualsIsNullSafe() {
        assertThat(UiSecurity.constantTimeEquals("abc", "abc")).isTrue();
        assertThat(UiSecurity.constantTimeEquals("abc", "abd")).isFalse();
        assertThat(UiSecurity.constantTimeEquals("abc", null)).isFalse();
        assertThat(UiSecurity.constantTimeEquals(null, null)).isFalse();
    }

    @Test
    void tokensAreLongAndDistinct() {
        String a = UiSecurity.newToken(), b = UiSecurity.newToken();
        assertThat(a).hasSize(43).isNotEqualTo(b).matches("[A-Za-z0-9_-]+");
    }

    @Test
    void hmacWebhookSignature() {
        byte[] secret = "s3cr3t".getBytes(StandardCharsets.UTF_8);
        byte[] body = "{\"ref\":\"main\"}".getBytes(StandardCharsets.UTF_8);
        String sig = UiSecurity.signHmacSha256(secret, body);
        assertThat(sig).startsWith("sha256=").hasSize(71);
        assertThat(UiSecurity.verifyHmacSha256(secret, body, sig)).isTrue();
        assertThat(UiSecurity.verifyHmacSha256(secret, body, sig.substring(7))).isTrue();
        assertThat(UiSecurity.verifyHmacSha256(secret, body, sig.toUpperCase().replace("SHA256=", "sha256="))).isTrue();
        // tampered body, wrong secret, missing/short/garbage signatures, no secret configured: all refused
        assertThat(UiSecurity.verifyHmacSha256(secret, "{\"ref\":\"evil\"}".getBytes(StandardCharsets.UTF_8), sig)).isFalse();
        assertThat(UiSecurity.verifyHmacSha256("other".getBytes(StandardCharsets.UTF_8), body, sig)).isFalse();
        assertThat(UiSecurity.verifyHmacSha256(secret, body, null)).isFalse();
        assertThat(UiSecurity.verifyHmacSha256(secret, body, "sha256=")).isFalse();
        assertThat(UiSecurity.verifyHmacSha256(secret, body, "sha256=" + "zz".repeat(32))).isFalse();
        assertThat(UiSecurity.verifyHmacSha256(new byte[0], body, sig)).isFalse();
        assertThat(UiSecurity.verifyHmacSha256(null, body, sig)).isFalse();
    }
}
