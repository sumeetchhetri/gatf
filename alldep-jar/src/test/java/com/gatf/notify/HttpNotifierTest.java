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
package com.gatf.notify;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.schedule.RunRecord;
import com.sun.net.httpserver.HttpServer;

/** Δ198: Slack, Teams and webhook delivery against a fixture receiver. */
class HttpNotifierTest {

    @TempDir
    Path root;
    HttpServer srv;
    final List<String> hits = Collections.synchronizedList(new ArrayList<>());
    volatile String contentType;

    @BeforeEach
    void start() throws IOException {
        srv = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        srv.createContext("/", ex -> {
            String p = ex.getRequestURI().getPath();
            try (InputStream in = ex.getRequestBody()) {
                hits.add(p + " " + new String(in.readAllBytes(), StandardCharsets.UTF_8));
            }
            contentType = ex.getRequestHeaders().getFirst("Content-Type");
            if (p.startsWith("/redirect")) {
                ex.getResponseHeaders().add("Location", "http://127.0.0.1:" + srv.getAddress().getPort() + "/elsewhere");
                ex.sendResponseHeaders(307, -1);
            } else if (p.startsWith("/status/")) {
                ex.sendResponseHeaders(Integer.parseInt(p.substring(8)), -1);
            } else {
                ex.sendResponseHeaders(200, -1);
            }
            ex.close();
        });
        srv.start();
    }

    @AfterEach
    void stop() {
        srv.stop(0);
    }

    NotifyConfig.NotifierSpec spec(String type, String path) throws IOException {
        Path f = root.resolve(type + path.replaceAll("[^a-z0-9]", "_") + ".url");
        Files.writeString(f, "http://127.0.0.1:" + srv.getAddress().getPort() + path);
        NotifyConfig.NotifierSpec s = new NotifyConfig.NotifierSpec();
        s.id = type;
        s.type = type;
        s.url = "${secret:file:" + f.getFileName() + "}";
        return s;
    }

    static NotifyMessage msg() {
        RunRecord r = new RunRecord();
        r.id = "r9";
        r.scheduleId = "smoke";
        r.status = RunRecord.Status.FAILED;
        r.message = "1 testcases have failed";
        return NotifyMessage.of(r, null, null, null);
    }

    @Test
    void slackAndTeamsPostTheirJson() throws Exception {
        NotifyListener.create(spec("slack", "/slack-hook"), root.toFile()).send(msg(), 5000);
        NotifyListener.create(spec("teams", "/teams-hook"), root.toFile()).send(msg(), 5000);
        assertThat(hits).hasSize(2);
        ObjectMapper om = new ObjectMapper();
        assertThat(om.readTree(hits.get(0).substring(hits.get(0).indexOf(' ') + 1)).get("text").asText()).startsWith("*GATF: smoke failed");
        assertThat(om.readTree(hits.get(1).substring(hits.get(1).indexOf(' ') + 1)).get("type").asText()).isEqualTo("message");
        assertThat(contentType).startsWith("application/json");
    }

    @Test
    void redirectsAreNotFollowed() throws Exception {
        Notifier n = NotifyListener.create(spec("webhook", "/redirect"), root.toFile());
        assertThatThrownBy(() -> n.send(msg(), 5000)).isInstanceOf(Notifier.Permanent.class).hasMessage("HTTP 307");
        assertThat(hits).hasSize(1);
    }

    @Test
    void clientErrorsArePermanentServerErrorsAreRetryable() throws Exception {
        assertThatThrownBy(() -> NotifyListener.create(spec("webhook", "/status/404"), root.toFile()).send(msg(), 5000))
                .isInstanceOf(Notifier.Permanent.class);
        for (String s : new String[] { "429", "503", "408" }) {
            assertThatThrownBy(() -> NotifyListener.create(spec("webhook", "/status/" + s), root.toFile()).send(msg(), 5000))
                    .isInstanceOf(IOException.class).hasMessage("HTTP " + s);
        }
    }

    @Test
    void aNonHttpUrlFromTheSecretIsRefusedWithoutEchoingIt() throws Exception {
        Files.writeString(root.resolve("bad.url"), "file:///etc/passwd-secretish-value");
        NotifyConfig.NotifierSpec s = spec("webhook", "/x");
        s.url = "${secret:file:bad.url}";
        assertThatThrownBy(() -> NotifyListener.create(s, root.toFile()).send(msg(), 5000)).isInstanceOf(Notifier.Permanent.class)
                .hasMessageContaining("${secret:file:bad.url}").hasMessageNotContaining("passwd");
        assertThat(hits).isEmpty();
    }

    @Test
    void restrictedHeadersArePermanentAndRefsInHeadersResolve() throws Exception {
        Files.writeString(root.resolve("tok"), "header-token-value-1234");
        NotifyConfig.NotifierSpec s = spec("webhook", "/h");
        s.headers = Map.of("Host", "evil.example.com");
        assertThatThrownBy(() -> NotifyListener.create(s, root.toFile()).send(msg(), 5000)).isInstanceOf(Notifier.Permanent.class)
                .hasMessageContaining("header Host");
        s.headers = Map.of("X-Api-Key", "${secret:file:tok}");
        NotifyListener.create(s, root.toFile()).send(msg(), 5000);
        assertThat(hits).hasSize(1);
    }
}
