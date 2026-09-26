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

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.gatf.schedule.WebhookVerifier.Verdict;

/** Δ197: HMAC webhook verification (GATF and GitHub schemes), clock skew and replay. */
class WebhookVerifierTest {

    static final byte[] KEY = "0123456789abcdef-secret".getBytes(StandardCharsets.UTF_8);
    static final byte[] BODY = "{\"ref\":\"main\"}".getBytes(StandardCharsets.UTF_8);
    static final long NOW = 1_800_000_000L;

    static Map<String, String> gatf(long ts, byte[] key, byte[] body) {
        Map<String, String> h = new HashMap<>();
        h.put(WebhookVerifier.H_TIMESTAMP, Long.toString(ts));
        h.put(WebhookVerifier.H_SIGNATURE, WebhookVerifier.sign(key, Long.toString(ts), body));
        return h;
    }

    @Test
    void signedCallPassesOnceThenIsAReplay() {
        WebhookVerifier v = new WebhookVerifier();
        Map<String, String> h = gatf(NOW, KEY, BODY);
        assertThat(v.verify(KEY, false, h::get, BODY, NOW)).isEqualTo(Verdict.OK);
        assertThat(v.verify(KEY, false, h::get, BODY, NOW + 1)).isEqualTo(Verdict.REPLAY);
    }

    @Test
    void unsignedAndHalfSignedAreRefused() {
        WebhookVerifier v = new WebhookVerifier();
        assertThat(v.verify(KEY, false, k -> null, BODY, NOW)).isEqualTo(Verdict.MISSING_SIGNATURE);
        Map<String, String> h = gatf(NOW, KEY, BODY);
        h.remove(WebhookVerifier.H_TIMESTAMP);
        assertThat(v.verify(KEY, false, h::get, BODY, NOW)).isEqualTo(Verdict.MISSING_SIGNATURE);
    }

    @Test
    void wrongKeyTamperedBodyOrMovedTimestampFail() {
        WebhookVerifier v = new WebhookVerifier();
        Map<String, String> h = gatf(NOW, "another-secret-of-16+".getBytes(StandardCharsets.UTF_8), BODY);
        assertThat(v.verify(KEY, false, h::get, BODY, NOW)).isEqualTo(Verdict.BAD_SIGNATURE);
        Map<String, String> ok = gatf(NOW, KEY, BODY);
        assertThat(v.verify(KEY, false, ok::get, "{\"ref\":\"evil\"}".getBytes(StandardCharsets.UTF_8), NOW)).isEqualTo(Verdict.BAD_SIGNATURE);
        ok.put(WebhookVerifier.H_TIMESTAMP, Long.toString(NOW + 1));   // signature was over the old timestamp
        assertThat(v.verify(KEY, false, ok::get, BODY, NOW)).isEqualTo(Verdict.BAD_SIGNATURE);
    }

    @Test
    void staleOrFutureTimestampsAreRefused() {
        WebhookVerifier v = new WebhookVerifier();
        Map<String, String> old = gatf(NOW - 301, KEY, BODY);
        assertThat(v.verify(KEY, false, old::get, BODY, NOW)).isEqualTo(Verdict.STALE_TIMESTAMP);
        Map<String, String> fut = gatf(NOW + 301, KEY, BODY);
        assertThat(v.verify(KEY, false, fut::get, BODY, NOW)).isEqualTo(Verdict.STALE_TIMESTAMP);
        Map<String, String> edge = gatf(NOW - 300, KEY, BODY);
        assertThat(v.verify(KEY, false, edge::get, BODY, NOW)).isEqualTo(Verdict.OK);
        Map<String, String> junk = gatf(NOW, KEY, BODY);
        junk.put(WebhookVerifier.H_TIMESTAMP, "soon");
        assertThat(v.verify(KEY, false, junk::get, BODY, NOW)).isNotEqualTo(Verdict.OK);
    }

    @Test
    void malformedSignatureHeadersFailCleanly() {
        WebhookVerifier v = new WebhookVerifier();
        for (String bad : new String[] { "", "sha256=", "sha1=abcd", "sha256=zz", "sha256=" + "g".repeat(64), "sha256=" + "0".repeat(63) }) {
            Map<String, String> h = gatf(NOW, KEY, BODY);
            h.put(WebhookVerifier.H_SIGNATURE, bad);
            assertThat(v.verify(KEY, false, h::get, BODY, NOW)).as(bad).isEqualTo(Verdict.BAD_SIGNATURE);
        }
        Map<String, String> upper = gatf(NOW, KEY, BODY);
        upper.put(WebhookVerifier.H_SIGNATURE, upper.get(WebhookVerifier.H_SIGNATURE).toUpperCase());
        assertThat(v.verify(KEY, false, upper::get, BODY, NOW)).isEqualTo(Verdict.OK);
    }

    @Test
    void githubSchemeOnlyWhenEnabledAndNeedsAFreshDeliveryId() {
        WebhookVerifier v = new WebhookVerifier();
        Map<String, String> h = new HashMap<>();
        h.put(WebhookVerifier.H_GITHUB_SIGNATURE, WebhookVerifier.signGithub(KEY, BODY));
        h.put(WebhookVerifier.H_GITHUB_DELIVERY, "d-1");
        assertThat(v.verify(KEY, false, h::get, BODY, NOW)).isEqualTo(Verdict.MISSING_SIGNATURE);
        assertThat(v.verify(KEY, true, h::get, BODY, NOW)).isEqualTo(Verdict.OK);
        assertThat(v.verify(KEY, true, h::get, BODY, NOW + 5)).isEqualTo(Verdict.REPLAY);
        h.remove(WebhookVerifier.H_GITHUB_DELIVERY);
        assertThat(v.verify(KEY, true, h::get, BODY, NOW)).isEqualTo(Verdict.MISSING_SIGNATURE);
        h.put(WebhookVerifier.H_GITHUB_DELIVERY, "d-2");
        assertThat(v.verify(KEY, true, h::get, "x".getBytes(StandardCharsets.UTF_8), NOW)).isEqualTo(Verdict.BAD_SIGNATURE);
    }

    @Test
    void replayMemoryExpiresAfterTheWindow() {
        WebhookVerifier v = new WebhookVerifier();
        Map<String, String> h = gatf(NOW, KEY, BODY);
        assertThat(v.verify(KEY, false, h::get, BODY, NOW)).isEqualTo(Verdict.OK);
        // much later the same signature is stale anyway, so forgetting it is safe
        assertThat(v.verify(KEY, false, h::get, BODY, NOW + 10_000)).isEqualTo(Verdict.STALE_TIMESTAMP);
    }
}
