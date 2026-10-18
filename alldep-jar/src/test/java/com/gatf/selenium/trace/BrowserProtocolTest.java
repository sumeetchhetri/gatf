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

import org.junit.jupiter.api.Test;

/** Δ212: browserProtocol (cdp | bidi | hybrid | auto) and its precedence over / under traceProtocol and routeProtocol. */
class BrowserProtocolTest {

    @Test
    void configuredModeDefaultsToAutoAndTheSystemPropertyWins() {
        assertThat(BrowserProtocol.configured(null, null)).isEqualTo("auto");
        assertThat(BrowserProtocol.configured("", "  ")).isEqualTo("auto");
        assertThat(BrowserProtocol.configured(null, "CDP")).isEqualTo("cdp");
        assertThat(BrowserProtocol.configured(" Bidi ", "cdp")).isEqualTo("bidi");     // -Dgatf.browserProtocol wins
        assertThat(BrowserProtocol.configured("nonsense", "hybrid")).isEqualTo("hybrid");
        assertThat(BrowserProtocol.configured(null, "webdriver")).isEqualTo("auto");    // unknown means auto
        assertThat(BrowserProtocol.normalize("x")).isNull();
    }

    @Test
    void resolvePerSession() {
        // auto (and hybrid): hybrid with both, BiDi only with the no-op CDP (Δ211), CDP only without a BiDi socket
        for (String m : new String[] { "auto", "hybrid", null, "junk" }) {
            assertThat(BrowserProtocol.resolve(m, true, true)).isEqualTo("hybrid");
            assertThat(BrowserProtocol.resolve(m, false, true)).isEqualTo("bidi");
            assertThat(BrowserProtocol.resolve(m, true, false)).isEqualTo("cdp");
            assertThat(BrowserProtocol.resolve(m, false, false)).isEqualTo("none");
        }
        assertThat(BrowserProtocol.resolve("cdp", true, true)).isEqualTo("cdp");
        assertThat(BrowserProtocol.resolve("cdp", false, true)).isEqualTo("bidi");     // Δ211 behaviour kept
        assertThat(BrowserProtocol.resolve("cdp", false, false)).isEqualTo("none");
        assertThat(BrowserProtocol.resolve("bidi", true, true)).isEqualTo("bidi");
        assertThat(BrowserProtocol.resolve("bidi", true, false)).isEqualTo("cdp");     // no socket: CDP, warned by the caller
        assertThat(BrowserProtocol.usesCdp("hybrid")).isTrue();
        assertThat(BrowserProtocol.usesCdp("cdp")).isTrue();
        assertThat(BrowserProtocol.usesCdp("bidi")).isFalse();
        assertThat(BrowserProtocol.usesCdp("none")).isFalse();
    }

    @Test
    void chromiumAsksForABidiSocketUnlessCdp() {
        assertThat(BrowserProtocol.wantsBidiSocket(null, "chrome")).isTrue();          // default auto
        assertThat(BrowserProtocol.wantsBidiSocket("auto", "edge")).isTrue();
        assertThat(BrowserProtocol.wantsBidiSocket("hybrid", "chrome")).isTrue();
        assertThat(BrowserProtocol.wantsBidiSocket("bidi", "chrome")).isTrue();
        assertThat(BrowserProtocol.wantsBidiSocket("cdp", "chrome")).isFalse();        // the pre-Δ212 session
        assertThat(BrowserProtocol.wantsBidiSocket("auto", "firefox")).isTrue();       // wave 3: Firefox's session features need it
        assertThat(BrowserProtocol.wantsBidiSocket("cdp", "firefox")).isFalse();
        assertThat(BrowserProtocol.wantsBidiSocket("auto", "opera")).isFalse();        // other browsers: unchanged rules
        assertThat(BrowserProtocol.wantsBidiSocket("auto", "safari")).isFalse();
    }

    @Test
    void traceProtocolPrecedence() {
        // an explicit traceProtocol overrides browserProtocol (verifier M2: an explicit cdp too)
        assertThat(BrowserProtocol.traceProtocol("bidi", "hybrid")).isEqualTo("bidi");
        assertThat(BrowserProtocol.traceProtocol("hybrid", "cdp")).isEqualTo("hybrid");
        assertThat(BrowserProtocol.traceProtocol("cdp", "hybrid")).isEqualTo("cdp");
        assertThat(BrowserProtocol.traceProtocol(" CDP ", "bidi")).isEqualTo("cdp");
        // unset (or auto) follows the session, CDP when it has none
        assertThat(BrowserProtocol.traceProtocol(null, "hybrid")).isEqualTo("hybrid");
        assertThat(BrowserProtocol.traceProtocol(null, "bidi")).isEqualTo("bidi");
        assertThat(BrowserProtocol.traceProtocol("auto", "cdp")).isEqualTo("cdp");
        assertThat(BrowserProtocol.traceProtocol(null, "none")).isEqualTo("cdp");
        assertThat(BrowserProtocol.traceProtocol("", null)).isEqualTo("cdp");
    }

    @Test
    void routeProtocolPrecedence() {
        assertThat(BrowserProtocol.routeProtocol("bidi", "hybrid", "cdp")).isEqualTo("bidi");    // -Dgatf.routeProtocol first
        assertThat(BrowserProtocol.routeProtocol("CDP", "bidi", "hybrid")).isEqualTo("cdp");
        assertThat(BrowserProtocol.routeProtocol(null, "bidi", "hybrid")).isEqualTo("bidi");    // then traceProtocol
        assertThat(BrowserProtocol.routeProtocol(null, "cdp", "hybrid")).isEqualTo("cdp");
        assertThat(BrowserProtocol.routeProtocol("", null, "hybrid")).isEqualTo("hybrid");      // then the session
        assertThat(BrowserProtocol.routeProtocol("auto", null, "bidi")).isEqualTo("bidi");
        assertThat(BrowserProtocol.routeProtocol(null, null, "auto")).isEqualTo("auto");        // before a session: the mode
    }

    @Test
    void cdpDisableProperty() {
        String old = System.getProperty(BrowserProtocol.CDP_DISABLE_PROP);
        try {
            System.clearProperty(BrowserProtocol.CDP_DISABLE_PROP);
            assertThat(BrowserProtocol.cdpDisabled()).isFalse();
            System.setProperty(BrowserProtocol.CDP_DISABLE_PROP, "true");
            assertThat(BrowserProtocol.cdpDisabled()).isTrue();
        } finally {
            if (old == null) System.clearProperty(BrowserProtocol.CDP_DISABLE_PROP); else System.setProperty(BrowserProtocol.CDP_DISABLE_PROP, old);
        }
    }
}
