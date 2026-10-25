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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.ui.http.GatfHttpServer;
import com.gatf.ui.http.GatfServerOptions;

/** Δ220: the console's TLS keystore password never reaches a message, a toString or the console output. */
class UiTlsSecretTest {

    static final String PW = "s3cret-ks-pw-220-zq";

    @TempDir Path dir;

    @Test
    void optionsNeverShowThePassword() throws Exception {
        Path ks = Files.write(dir.resolve("ks.p12"), new byte[] { 1, 2, 3 });
        GatfServerOptions o = GatfConfigToolUtil.serverOptions("127.0.0.1", 0, ks.toString(), PW, null);
        assertThat(o.tls()).isTrue();
        assertThat(o.toString()).doesNotContain(PW);
        assertThat(new String(o.keystorePassword())).isEqualTo(PW);
        assertThat(GatfConfigToolUtil.serverOptions("127.0.0.1", 0, null, PW, null).tls()).isFalse();
    }

    @Test
    void aMissingKeystoreOrABadOneFailsWithoutThePassword() throws Exception {
        assertThatThrownBy(() -> GatfConfigToolUtil.serverOptions("127.0.0.1", 0, dir.resolve("none.p12").toString(), PW, null))
                .isInstanceOf(IllegalArgumentException.class).message().doesNotContain(PW);
        Path ks = Files.write(dir.resolve("junk.p12"), "not a keystore".getBytes(StandardCharsets.UTF_8));
        PrintStream out = System.out, err = System.err;
        ByteArrayOutputStream cap = new ByteArrayOutputStream();
        PrintStream p = new PrintStream(cap, true, StandardCharsets.UTF_8);
        Throwable t;
        try {
            System.setOut(p);
            System.setErr(p);
            GatfHttpServer s = GatfHttpServer.create(GatfConfigToolUtil.serverOptions("127.0.0.1", 0, ks.toString(), PW, null));
            t = org.junit.jupiter.api.Assertions.assertThrows(Exception.class, s::start);
            s.shutdownNow();
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
        for (Throwable c = t; c != null; c = c.getCause()) assertThat(String.valueOf(c.getMessage())).doesNotContain(PW);
        assertThat(cap.toString(StandardCharsets.UTF_8)).doesNotContain(PW);
    }
}
