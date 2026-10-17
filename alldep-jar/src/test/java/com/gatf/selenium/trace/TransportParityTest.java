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

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

/** G10 — hybrid routing (BiDi first, CDP only for CPU/coverage/screencast), BiDi BytesValue decoding. */
class TransportParityTest {

    static final class Fake implements BrowserControl {
        final String name;
        final Set<Capability> caps;
        final List<String> calls = new ArrayList<String>();

        Fake(String name, Set<Capability> caps) {
            this.name = name;
            this.caps = caps;
        }

        public boolean supports(Capability c) { return caps.contains(c); }
        public void enableNetwork(NetworkListener l) { calls.add("net"); }
        public void disableNetwork() { }
        public void enableConsole(ConsoleListener l) { calls.add("console"); }
        public void disableConsole() { }
        public String captureDomSnapshot() { calls.add("dom"); return name; }
        public byte[] captureScreenshot() { calls.add("shot"); return new byte[0]; }
        public byte[] fetchBody(String id) { calls.add("body"); return name.getBytes(StandardCharsets.UTF_8); }
        public void startCpu() { calls.add("cpu"); }
        public void startCoverage() { calls.add("cov"); }
        public void enableVideo(VideoListener l) { calls.add("video"); }
        public byte[] printPdf() { calls.add("pdf"); return new byte[] { 1 }; }
        public void close() { calls.add("close"); }
    }

    @Test
    void hybridKeepsCdpToTheChromiumOnlyDomains() {
        Fake bidi = new Fake("bidi", EnumSet.of(Capability.NETWORK, Capability.CONSOLE, Capability.DOM_SNAPSHOT,
                Capability.SCREENSHOT, Capability.METRICS, Capability.RESPONSE_BODY, Capability.PRINT_PDF));
        Fake cdp = new Fake("cdp", EnumSet.allOf(Capability.class));
        HybridTransport h = new HybridTransport(bidi, cdp);

        for (Capability c : Capability.values()) assertThat(h.supports(c)).isTrue();          // full parity on Chromium
        h.enableNetwork(null);
        h.enableConsole(null);
        h.captureDomSnapshot();
        h.fetchBody("r1");
        h.printPdf();
        h.startCpu();
        h.startCoverage();
        h.enableVideo(null);
        assertThat(bidi.calls).containsExactly("net", "dom", "body", "pdf");                   // BiDi-first
        assertThat(cdp.calls).containsExactly("console", "cpu", "cov", "video");               // Δ212: console stays on CDP (Log entries)
        h.close();
        assertThat(bidi.calls.contains("close") && cdp.calls.contains("close")).isTrue();
    }

    @Test
    void hybridWithoutCdpScreencastFallsBackToBidiPolling() {
        Fake bidi = new Fake("bidi", EnumSet.of(Capability.SCREENCAST));
        Fake cdp = new Fake("cdp", EnumSet.noneOf(Capability.class));
        HybridTransport h = new HybridTransport(bidi, cdp);
        assertThat(h.supports(Capability.SCREENCAST)).isTrue();
        assertThat(h.supports(Capability.CPU_PROFILE)).isFalse();
        h.enableVideo(null);
        assertThat(bidi.calls).containsExactly("video");
    }

    @Test
    void bidiBytesValueDecoding() {
        Map<String, Object> s = new LinkedHashMap<String, Object>();
        s.put("type", "string");
        s.put("value", "{\"ok\":true}");
        assertThat(new String(BiDiTransport.decodeBytes(s), StandardCharsets.UTF_8)).isEqualTo("{\"ok\":true}");
        Map<String, Object> b = new LinkedHashMap<String, Object>();
        b.put("type", "base64");
        b.put("value", "AAEC");
        assertThat(Arrays.equals(BiDiTransport.decodeBytes(b), new byte[] { 0, 1, 2 })).isTrue();
        assertThat(BiDiTransport.decodeBytes(null) == null).isTrue();
        assertThat(new TraceConfig().setVideoPollFps(99).getVideoPollFps()).isEqualTo(10);    // clamped
    }

    // ---------------- Δ212: parity matrix (every CDP-backed feature x {cdp, hybrid, bidi, auto + no-op CDP}) ----------------

    /** A side that serves the given features and records the session-feature calls; {@code decline} answers false at run time. */
    static final class SFake implements BrowserControl {
        final Set<Capability> caps;
        final Set<SessionFeature> session;
        final Set<SessionFeature> decline;
        final List<String> calls = new ArrayList<String>();

        SFake(Set<Capability> caps, Set<SessionFeature> session, Set<SessionFeature> decline) {
            this.caps = caps;
            this.session = session;
            this.decline = decline;
        }

        boolean call(SessionFeature f) { calls.add(f.name()); return !decline.contains(f); }
        public boolean supports(Capability c) { return caps.contains(c); }
        public boolean supportsSession(SessionFeature f) { return session.contains(f); }
        public void enableNetwork(NetworkListener l) { }
        public void disableNetwork() { }
        public void enableConsole(ConsoleListener l) { calls.add("console"); }
        public void disableConsole() { }
        public String captureDomSnapshot() { return null; }
        public byte[] captureScreenshot() { return null; }
        public byte[] fetchBody(String id) { return null; }
        public void close() { }
        public boolean logConsole(java.util.function.Consumer<String> out) { return call(SessionFeature.CONSOLE_LOG); }
        public boolean logNetwork(java.util.function.Consumer<String> out) { return call(SessionFeature.NETWORK_LOG); }
        public boolean trackTabs(TabListener l) { return call(SessionFeature.TAB_TRACKING); }
        public boolean disableCache() { return call(SessionFeature.CACHE_DISABLED); }
        public boolean ignoreCertErrors() { return call(SessionFeature.INSECURE_CERTS); }
        public boolean captureResponses(ResponseTap t) { return call(SessionFeature.RESPONSE_CAPTURE); }
        public boolean setFileInput(Object e, List<String> f) { return call(SessionFeature.FILE_UPLOAD); }
        public void responseCaptureWindow(boolean open) { calls.add(open ? "window-open" : "window-close"); }
    }

    @Test
    void chromiumMatrixHybridAndAutoEqualCdp() {
        List<ParityMatrix.Row> rows = ParityMatrix.chromium();
        assertThat(rows).hasSize(Capability.values().length + SessionFeature.values().length);
        assertThat(ParityMatrix.hybridGaps(rows)).isEmpty();                                   // zero feature loss
        for (ParityMatrix.Row r : rows) {
            assertThat(r.cdp).as(r.feature).isEqualTo(ParityMatrix.Side.CDP);                 // CDP serves everything on Chromium
            assertThat(r.hybrid).as(r.feature).isNotEqualTo(ParityMatrix.Side.NONE);
        }
        // auto picks hybrid when both exist and BiDi only when CDP is the no-op binding: the columns the table shows
        assertThat(BrowserProtocol.resolve("auto", true, true)).isEqualTo("hybrid");
        assertThat(BrowserProtocol.resolve("auto", false, true)).isEqualTo("bidi");
        // hybrid keeps CDP exactly where BiDi has no command or serves less
        Map<String, ParityMatrix.Side> h = new LinkedHashMap<String, ParityMatrix.Side>();
        for (ParityMatrix.Row r : rows) h.put(r.feature, r.hybrid);
        for (String f : new String[] { "CPU_PROFILE", "COVERAGE", "SCREENCAST", "METRICS", "CONSOLE", "DOM_SNAPSHOT_RICH", "ROUTE",
                "CONSOLE_LOG", "RESPONSE_CAPTURE", "FILE_UPLOAD" }) {
            assertThat(h.get(f)).as(f).isEqualTo(ParityMatrix.Side.CDP);
        }
        for (String f : new String[] { "NETWORK", "RESPONSE_BODY", "DOM_SNAPSHOT", "SCREENSHOT", "PRINT_PDF",
                "NETWORK_LOG", "TAB_TRACKING", "CACHE_DISABLED", "INSECURE_CERTS" }) {
            assertThat(h.get(f)).as(f).isEqualTo(ParityMatrix.Side.BIDI);
        }
    }

    @Test
    void hybridNeverLosesAFeatureWhateverBidiSupports() {
        // every subset of what the BiDi side may serve (browser / driver versions differ): hybrid still serves all CDP
        // serves, and never routes a feature to a BiDi side that serves it at reduced fidelity
        Capability[] cs = Capability.values();
        SessionFeature[] fs = SessionFeature.values();
        BrowserControl cdp = ParityMatrix.chromiumCdp();
        for (int m = 0; m < (1 << cs.length); m++) {
            Set<Capability> caps = EnumSet.noneOf(Capability.class);
            for (int i = 0; i < cs.length; i++) if ((m & (1 << i)) != 0) caps.add(cs[i]);
            Set<SessionFeature> ses = EnumSet.noneOf(SessionFeature.class);
            for (int i = 0; i < fs.length; i++) if (((m * 31 + i) & 1) != 0 || m % (i + 2) == 0) ses.add(fs[i]);
            List<ParityMatrix.Row> rows = ParityMatrix.rows(cdp, new ParityMatrix.Declared(caps, ses));
            assertThat(ParityMatrix.hybridGaps(rows)).as("bidi=" + caps + " " + ses).isEmpty();
        }
        for (int m = 0; m < (1 << fs.length); m++) {
            Set<SessionFeature> ses = EnumSet.noneOf(SessionFeature.class);
            for (int i = 0; i < fs.length; i++) if ((m & (1 << i)) != 0) ses.add(fs[i]);
            assertThat(ParityMatrix.hybridGaps(ParityMatrix.rows(cdp, new ParityMatrix.Declared(EnumSet.noneOf(Capability.class), ses)))).isEmpty();
        }
    }

    @Test
    void bidiOnlyListsCdpOnlyFeaturesAsUnavailableAndWarnsOncePerRun() {
        List<ParityMatrix.Row> rows = ParityMatrix.chromium();
        assertThat(ParityMatrix.unavailableInBidi(rows)).containsExactly("SCREENCAST", "CPU_PROFILE", "COVERAGE");
        assertThat(ParityMatrix.reducedInBidi(rows)).containsExactly("CONSOLE", "METRICS", "DOM_SNAPSHOT_RICH", "CONSOLE_LOG");
        String w = ParityMatrix.bidiOnlyWarning("browserProtocol auto", rows);
        assertThat(w).contains("WARNING").contains("SCREENCAST, CPU_PROFILE, COVERAGE").contains("never failed");
        Object run1 = new Object(), run2 = new Object();
        List<String> log = new ArrayList<String>();
        assertThat(ParityMatrix.warnOnce(run1, w, log::add)).isTrue();
        assertThat(ParityMatrix.warnOnce(run1, w, log::add)).isFalse();                       // one warning per run
        assertThat(ParityMatrix.warnOnce(run2, w, log::add)).isTrue();                        // the next run warns again
        assertThat(ParityMatrix.warnOnce(run2, null, log::add)).isFalse();
        assertThat(log).hasSize(2);
        // a side with everything has nothing to warn about
        assertThat(ParityMatrix.bidiOnlyWarning("x", ParityMatrix.rows(ParityMatrix.chromiumCdp(),
                new ParityMatrix.Declared(EnumSet.allOf(Capability.class), EnumSet.allOf(SessionFeature.class))))).isNotNull();   // reduced still listed
    }

    @Test
    void hybridSessionFeaturesCallTheRoutedSideAndFallBackAtRunTime() {
        SFake bidi = new SFake(EnumSet.noneOf(Capability.class), EnumSet.allOf(SessionFeature.class), EnumSet.of(SessionFeature.CACHE_DISABLED));
        SFake cdp = new SFake(EnumSet.allOf(Capability.class), EnumSet.allOf(SessionFeature.class), EnumSet.noneOf(SessionFeature.class));
        HybridTransport h = new HybridTransport(bidi, cdp);
        assertThat(h.logConsole(x -> { })).isTrue();
        assertThat(h.logNetwork(x -> { })).isTrue();
        assertThat(h.trackTabs(null)).isTrue();
        assertThat(h.disableCache()).isTrue();                                                // BiDi refused: CDP did it
        assertThat(h.ignoreCertErrors()).isTrue();
        assertThat(h.captureResponses(null)).isTrue();
        assertThat(h.setFileInput(null, null)).isTrue();
        assertThat(bidi.calls).containsExactly("NETWORK_LOG", "TAB_TRACKING", "CACHE_DISABLED", "INSECURE_CERTS");
        assertThat(cdp.calls).containsExactly("CONSOLE_LOG", "CACHE_DISABLED", "RESPONSE_CAPTURE", "FILE_UPLOAD");
        // netapix follows route: with no CDP Fetch it goes to BiDi (its collector), never to a side that cannot route
        SFake bidi2 = new SFake(EnumSet.of(Capability.ROUTE), EnumSet.allOf(SessionFeature.class), EnumSet.noneOf(SessionFeature.class));
        SFake cdp2 = new SFake(EnumSet.noneOf(Capability.class), EnumSet.noneOf(SessionFeature.class), EnumSet.noneOf(SessionFeature.class));
        HybridTransport h2 = new HybridTransport(bidi2, cdp2);
        h2.responseCaptureWindow(true);                                                       // not capturing yet: no side told
        assertThat(h2.captureResponses(null)).isTrue();
        h2.responseCaptureWindow(true);                                                       // the window follows the capturing side
        h2.responseCaptureWindow(false);
        assertThat(bidi2.calls).containsExactly("RESPONSE_CAPTURE", "window-open", "window-close");
        assertThat(cdp2.calls).isEmpty();
        // neither side: unsupported, nothing called
        SFake none = new SFake(EnumSet.noneOf(Capability.class), EnumSet.noneOf(SessionFeature.class), EnumSet.noneOf(SessionFeature.class));
        HybridTransport hn = new HybridTransport(none, cdp2);
        for (SessionFeature f : SessionFeature.values()) assertThat(hn.supportsSession(f)).isFalse();
        assertThat(hn.disableCache()).isFalse();
        assertThat(none.calls).isEmpty();
    }

    @Test
    void hybridConsoleAndMetricsStayOnCdp() {
        Fake bidi = new Fake("bidi", EnumSet.of(Capability.CONSOLE, Capability.METRICS));
        Fake cdp = new Fake("cdp", EnumSet.allOf(Capability.class));
        HybridTransport h = new HybridTransport(bidi, cdp);
        assertThat(h.route(Capability.CONSOLE)).isSameAs(cdp);
        assertThat(h.route(Capability.METRICS)).isSameAs(cdp);
        // Firefox-like (no CDP side capability): BiDi serves them
        HybridTransport f = new HybridTransport(bidi, new Fake("cdp", EnumSet.noneOf(Capability.class)));
        assertThat(f.route(Capability.CONSOLE)).isSameAs(bidi);
        f.enableConsole(null);
        assertThat(bidi.calls).containsExactly("console");
    }

    @Test
    void docsTableIsGeneratedFromTheMatrix() throws Exception {
        java.nio.file.Path repo = java.nio.file.Paths.get(System.getProperty("user.dir")).getFileName().toString().equals("alldep-jar")
                ? java.nio.file.Paths.get("..").toAbsolutePath().normalize() : java.nio.file.Paths.get(".").toAbsolutePath().normalize();
        String doc = new String(java.nio.file.Files.readAllBytes(repo.resolve("docs/how-to/cdp-bidi-hybrid.md")), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
        // the table starts at its header row and ends at the first blank line (MDX pages take no HTML comment markers)
        String head = "| Feature | `cdp` |";
        assertThat(doc).contains(head);
        int from = doc.indexOf(head), to = doc.indexOf("\n\n", from);
        String table = doc.substring(from, to < 0 ? doc.length() : to + 1);
        assertThat(table).as("regenerate the table: ParityMatrix.main").isEqualTo(ParityMatrix.markdown(ParityMatrix.chromium()));
    }
}
