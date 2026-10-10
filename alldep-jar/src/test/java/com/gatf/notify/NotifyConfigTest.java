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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Δ198: gatf-notify.json validation. Secrets must be references; typos fail at load. */
class NotifyConfigTest {

    @TempDir
    Path dir;

    File write(String json) throws IOException {
        File f = dir.resolve(NotifyConfig.FILE).toFile();
        Files.write(f.toPath(), json.getBytes(StandardCharsets.UTF_8));
        return f;
    }

    static NotifyConfig.NotifierSpec slack(String url) {
        NotifyConfig.NotifierSpec n = new NotifyConfig.NotifierSpec();
        n.id = "s";
        n.type = "slack";
        n.url = url;
        return n;
    }

    static NotifyConfig.NotifierSpec email() {
        NotifyConfig.NotifierSpec n = new NotifyConfig.NotifierSpec();
        n.id = "m";
        n.type = "email";
        n.smtp = new NotifyConfig.Smtp();
        n.smtp.host = "smtp.example.com";
        n.smtp.username = "bot@example.com";
        n.smtp.password = "${secret:SMTP_PASSWORD}";
        n.from = "bot@example.com";
        n.to = List.of("qa@example.com");
        return n;
    }

    @Test
    void validFileLoads() throws IOException {
        NotifyConfig c = NotifyConfig.read(write("{\"baseUrl\":\"https://gatf.example.com\",\"notifiers\":["
                + "{\"id\":\"slack\",\"type\":\"slack\",\"url\":\"${secret:SLACK_WEBHOOK_URL}\",\"on\":[\"fail\",\"recover\"],\"schedules\":[\"nightly\"]},"
                + "{\"id\":\"teams\",\"type\":\"teams\",\"url\":\"${secret:vault:kv/ci#teams}\",\"on\":[\"always\"]},"
                + "{\"id\":\"hook\",\"type\":\"webhook\",\"url\":\"${secret:file:hook.url}\",\"headers\":{\"Authorization\":\"Bearer ${secret:HOOK_TOKEN}\",\"X-Team\":\"qa\"},\"template\":\"{{schedule}} {{event}}\"},"
                + "{\"id\":\"mail\",\"type\":\"email\",\"smtp\":{\"host\":\"smtp.example.com\",\"port\":465,\"security\":\"tls\",\"username\":\"bot@example.com\",\"password\":\"${secret:SMTP_PASSWORD}\"},"
                + "\"from\":\"bot@example.com\",\"to\":[\"qa@example.com\"],\"subject\":\"[GATF] {{schedule}} {{event}}\",\"attachResults\":true}]}"));
        assertThat(c.notifiers).hasSize(4);
        assertThat(c.notifiers.get(0).on).containsExactly("fail", "recover");
        assertThat(c.timeoutSeconds).isEqualTo(10);
        assertThat(c.retries).isEqualTo(2);
    }

    @Test
    void defaultRulesAreFailAndRecover() {
        assertThat(new NotifyConfig.NotifierSpec().on).containsExactly("fail", "recover");
    }

    @Test
    void literalWebhookUrlIsRefused() {
        assertThat(NotifyConfig.problems(slack("https://hooks.slack.com/services/T0/B0/abcdef"))).anyMatch(p -> p.contains("must be a secret reference"));
        assertThat(NotifyConfig.problems(slack("prefix ${secret:X}"))).anyMatch(p -> p.contains("must be a secret reference"));
        assertThat(NotifyConfig.problems(slack("${secret:vault:nokey}"))).anyMatch(p -> p.contains("not a valid secret reference"));
        assertThat(NotifyConfig.problems(slack(null))).anyMatch(p -> p.contains("url is required"));
        assertThat(NotifyConfig.problems(slack("${secret:SLACK_URL}"))).isEmpty();
    }

    @Test
    void literalSmtpPasswordIsRefused() {
        NotifyConfig.NotifierSpec m = email();
        assertThat(NotifyConfig.problems(m)).isEmpty();
        m.smtp.password = "hunter2-literal";
        assertThat(NotifyConfig.problems(m)).anyMatch(p -> p.contains("smtp.password must be a secret reference"));
    }

    @Test
    void emailNeedsHostFromAndRecipients() {
        NotifyConfig.NotifierSpec m = email();
        m.smtp.host = "";
        m.from = "not-an-address";
        m.to = List.of();
        m.smtp.security = "ssl3";
        m.smtp.port = 0;
        List<String> p = NotifyConfig.problems(m);
        assertThat(p).anyMatch(s -> s.contains("smtp.host"))
                .anyMatch(s -> s.contains("from must be"))
                .anyMatch(s -> s.contains("to needs"))
                .anyMatch(s -> s.contains("smtp.security"))
                .anyMatch(s -> s.contains("smtp.port"));
        m = email();
        m.to = List.of("a@b.com\r\nBcc: evil@x.com");
        assertThat(NotifyConfig.problems(m)).anyMatch(s -> s.contains("invalid address"));
        m = email();
        m.url = "${secret:X}";
        assertThat(NotifyConfig.problems(m)).anyMatch(s -> s.contains("url is not used by email"));
    }

    @Test
    void credentialHeadersMustBeReferences() {
        NotifyConfig.NotifierSpec h = slack("${secret:URL}");
        h.type = "webhook";
        h.headers = Map.of("Authorization", "Bearer abc123literal");
        assertThat(NotifyConfig.problems(h)).anyMatch(p -> p.contains("carries a credential"));
        h.headers = Map.of("X-Api-Key", "${secret:KEY}");
        assertThat(NotifyConfig.problems(h)).isEmpty();
        h.headers = Map.of("X-Team", "line\r\nInjected: 1");
        assertThat(NotifyConfig.problems(h)).anyMatch(p -> p.contains("invalid value"));
        h.headers = Map.of("Bad Header", "x");
        assertThat(NotifyConfig.problems(h)).anyMatch(p -> p.contains("invalid header name"));
        NotifyConfig.NotifierSpec s = slack("${secret:URL}");
        s.headers = Map.of("X-Team", "qa");
        assertThat(NotifyConfig.problems(s)).anyMatch(p -> p.contains("webhook notifiers only"));
    }

    @Test
    void rulesTypesIdsAndPlaceholdersAreChecked() {
        NotifyConfig.NotifierSpec s = slack("${secret:URL}");
        s.on = List.of("fail", "sometimes");
        s.template = "{{schedule}} {{nope}}";
        s.id = "bad id!";
        List<String> p = NotifyConfig.problems(s);
        assertThat(p).anyMatch(x -> x.contains("unknown rule `sometimes`"))
                .anyMatch(x -> x.contains("unknown placeholder {{nope}}"))
                .anyMatch(x -> x.contains("id must match"));
        s = slack("${secret:URL}");
        s.type = "pager";
        assertThat(NotifyConfig.problems(s)).anyMatch(x -> x.contains("type must be"));
        s = slack("${secret:URL}");
        s.on = List.of();
        assertThat(NotifyConfig.problems(s)).anyMatch(x -> x.contains("at least one"));
        s = slack("${secret:URL}");
        s.subject = "x";
        assertThat(NotifyConfig.problems(s)).anyMatch(x -> x.contains("email notifiers only"));
    }

    @Test
    void fileLevelChecksAndUnknownFields() throws IOException {
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"notifiers\":[],\"retrys\":3}"))).isInstanceOf(IOException.class)
                .hasMessageContaining("gatf-notify.json");
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"timeoutSeconds\":0,\"retries\":9,\"baseUrl\":\"https://u:p@host\",\"notifiers\":[]}")))
                .hasMessageContaining("timeoutSeconds").hasMessageContaining("retries").hasMessageContaining("credentials");
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"notifiers\":[{\"id\":\"a\",\"type\":\"slack\",\"url\":\"${secret:A}\"},"
                + "{\"id\":\"a\",\"type\":\"slack\",\"url\":\"${secret:B}\"}]}"))).hasMessageContaining("duplicate notifier id");
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"notifiers\":null}"))).hasMessageContaining("no \"notifiers\"");
    }

    @Test
    void readErrorsNameTheFieldNeverTheValue() throws IOException {
        String lit = "https://hooks.slack.com/services/T000/B000/LITERALSECRET";
        for (String json : new String[] { "{\"retries\":\"" + lit + "\",\"notifiers\":[]}",
                "{\"notifiers\":[{\"id\":\"a\",\"type\":\"slack\",\"on\":{\"x\":\"" + lit + "\"}}]}",
                "{\"notifiers\":[], \"" + lit + "\": 1}", "{\"notifiers\": [\"" + lit }) {
            assertThatThrownBy(() -> NotifyConfig.read(write(json))).isInstanceOf(IOException.class)
                    .hasMessageNotContaining("LITERALSECRET").hasMessageNotContaining("hooks.slack.com");
        }
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"retries\":\"x\",\"notifiers\":[]}"))).hasMessageContaining("`retries`").hasMessageContaining("line 1");
        assertThatThrownBy(() -> NotifyConfig.read(write("{\"notifiers\":[],\"retrys\":3}"))).hasMessageContaining("unknown field `retrys`");
    }
}
