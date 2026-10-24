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
package com.gatf.selenium.cdp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Δ216: ClientConfig credentials on the CDP handshake (CdpAuth), against the fake CDP server. */
class CdpAuthTest {

    static final String USER = "cloud_user_216";
    static final String KEY = "k3y-Δ216-s3cr3t";
    static final String BASIC = "Basic " + Base64.getEncoder().encodeToString((USER + ":" + KEY).getBytes(StandardCharsets.UTF_8));

    @AfterEach
    void clear() {
        CdpAuth.clear();
    }

    @Test
    void registeredCredentialsReachTheHandshakeAndAreNeverPrinted() throws Exception {
        try (FakeCdpServer server = new FakeCdpServer()) {
            CdpAuth.register("sid-1", USER, KEY);
            URI remote = URI.create("http://127.0.0.1:4444");
            Map<String, String> h = CdpAuth.apply("sid-1", new LinkedHashMap<String, String>(), server.uri(), remote);
            assertThat(h).containsEntry("Authorization", BASIC);
            CdpEndpoint ep = CdpEndpoint.of(Map.of("browserName", "chrome", "se:cdp", server.uri().toString()), remote).withHeaders(h);
            try (CdpClient c = CdpClient.open(ep.uri, ep.headers, Duration.ofSeconds(5))) {
                assertThat(server.handshakes.get(0).get("authorization")).isEqualTo(BASIC);
                for (String s : new String[] { ep.toString(), c.toString(), String.valueOf(ep.uri) }) {
                    assertThat(s).doesNotContain(USER).doesNotContain(KEY).doesNotContain(BASIC.substring(6));
                }
            }
        }
    }

    @Test
    void urlUserInfoWinsAndUnknownSessionsGetNothing() {
        CdpAuth.register("sid-1", USER, KEY);
        Map<String, String> url = CdpEndpoint.headers(URI.create("http://grid:pw@127.0.0.1:4444"));
        URI ws = URI.create("ws://127.0.0.1:4444/session/x/se/cdp"), remote = URI.create("http://127.0.0.1:4444");
        assertThat(CdpAuth.apply("sid-1", url, ws, remote)).isSameAs(url);
        Map<String, String> none = new LinkedHashMap<>();
        assertThat(CdpAuth.apply("other", none, ws, remote)).isSameAs(none).isEmpty();
        assertThat(CdpAuth.apply(null, none, ws, remote)).isEmpty();
        CdpAuth.forget("sid-1");
        assertThat(CdpAuth.has("sid-1")).isFalse();
        assertThat(CdpAuth.apply("sid-1", none, ws, remote)).isEmpty();
        CdpAuth.register("sid-2", null, KEY);                 // no user: nothing registered
        CdpAuth.register(null, USER, KEY);
        assertThat(CdpAuth.has("sid-2")).isFalse();
    }

    /** The credentials go to the Grid's host or its device cloud's own domain only, never to a third-party se:cdp host. */
    @Test
    void onlyTheGridsOwnHostOrCloudDomainGetsTheCredentials() {
        CdpAuth.register("s", USER, KEY);
        URI hub = URI.create("https://hub-cloud.browserstack.com/wd/hub");
        Map<String, String> none = new LinkedHashMap<>();
        assertThat(CdpAuth.apply("s", none, URI.create("wss://cdp.browserstack.com/s/se/cdp"), hub)).containsEntry("Authorization", BASIC);
        assertThat(CdpAuth.apply("s", none, URI.create("wss://hub-cloud.browserstack.com/s/se/cdp"), hub)).containsKey("Authorization");
        assertThat(CdpAuth.apply("s", none, URI.create("wss://cdp.attacker.example.net/s/se/cdp"), hub)).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("wss://browserstack.com.evil.net/s"), hub)).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("wss://evilbrowserstack.com/s"), hub)).isEmpty();
        // same last two labels is not enough (verifier round: public suffixes, shared cloud domains)
        assertThat(CdpAuth.apply("s", none, URI.create("wss://cdp.cloud.example.com/s"), URI.create("https://hub.cloud.example.com/"))).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("wss://evil.co.uk/x"), URI.create("https://hub.vendor.co.uk/"))).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("wss://attacker-bucket.s3.amazonaws.com/x"),
                URI.create("https://devicefarm.us-west-2.amazonaws.com/"))).isEmpty();
        // no clear-text downgrade from an https Grid
        assertThat(CdpAuth.apply("s", none, URI.create("ws://cdp.browserstack.com/s"), hub)).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("ws://hub-cloud.browserstack.com/s"), hub)).isEmpty();
        // IPs and single-label names: the same host only
        assertThat(CdpAuth.apply("s", none, URI.create("ws://10.0.0.7:4444/s/se/cdp"), URI.create("http://10.0.0.8:4444"))).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("ws://selenium-hub:4444/s/se/cdp"), URI.create("http://other-hub:4444"))).isEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("ws://selenium-hub:4444/s/se/cdp"), URI.create("http://SELENIUM-HUB:4444"))).isNotEmpty();
        assertThat(CdpAuth.apply("s", none, URI.create("ws://x/s"), null)).isEmpty();
        assertThat(CdpAuth.sameSite("[::1]", "[::1]")).isTrue();
        assertThat(CdpAuth.sameSite("", "")).isFalse();
        // a company cloud can be added; a bare TLD cannot
        System.setProperty("gatf.cdp.authDomains", "cloud.example.com, com ,.uk");
        try {
            assertThat(CdpAuth.apply("s", none, URI.create("wss://cdp.cloud.example.com/s"), URI.create("https://hub.cloud.example.com/"))).isNotEmpty();
            assertThat(CdpAuth.apply("s", none, URI.create("wss://evil.com/s"), URI.create("https://hub.other.com/"))).isEmpty();
            assertThat(CdpAuth.apply("s", none, URI.create("wss://evil.co.uk/x"), URI.create("https://hub.vendor.co.uk/"))).isEmpty();
        } finally {
            System.clearProperty("gatf.cdp.authDomains");
        }
    }

    @Test
    void theRegistryIsBounded() {
        for (int i = 0; i < 600; i++) CdpAuth.register("s" + i, USER, KEY);
        assertThat(CdpAuth.has("s0")).isFalse();
        assertThat(CdpAuth.has("s599")).isTrue();
    }
}
