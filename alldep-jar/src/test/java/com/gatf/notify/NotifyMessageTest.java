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

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.schedule.RunRecord;
import com.gatf.schedule.RunRecord.Status;
import com.gatf.secret.Redactor;

/** Δ198: message templates (summary, failed tests, links, profile) and their channel renderings. */
class NotifyMessageTest {

    static final ObjectMapper OM = new ObjectMapper();

    static RunRecord run(Status s, String message) {
        RunRecord r = new RunRecord();
        r.id = "r42";
        r.scheduleId = "nightly-api";
        r.trigger = RunRecord.Trigger.CRON;
        r.detail = "2026-11-16T02:00+05:30";
        r.status = s;
        r.message = message;
        r.durationMs = 83_500L;
        r.links.put("reports", "/app/#/reports");
        r.links.put("history", "/app/#/schedules?run=r42");
        return r;
    }

    static RunDetails details(int failures) {
        List<RunDetails.Failure> f = new ArrayList<>();
        for (int i = 0; i < failures; i++) f.add(new RunDetails.Failure("orders.xml › create order " + i, "expected 201 but was 500\nstack..."));
        return new RunDetails(f, "staging", null);
    }

    @Test
    void defaultTextHasSummaryFailedTestsLinksAndProfile() {
        NotifyMessage m = NotifyMessage.of(run(Status.FAILED, "2 testcases have failed"), null, details(2), "https://gatf.example.com/");
        String t = m.text(null);
        assertThat(t).contains("GATF: nightly-api failed (FAILED)")
                .contains("Run r42 · cron 2026-11-16T02:00+05:30 · 1 min 23 s · profile staging")
                .contains("2 testcases have failed")
                .contains("Failed tests (2):\n- orders.xml › create order 0: expected 201 but was 500\n- orders.xml › create order 1")
                .contains("Report: https://gatf.example.com/app/#/reports")
                .contains("History: https://gatf.example.com/app/#/schedules?run=r42")
                .doesNotContain("stack...");
        assertThat(m.subject(null)).isEqualTo("[GATF] nightly-api failed");
    }

    @Test
    void recoveredAndRelativeLinksWithoutBaseUrl() {
        NotifyMessage m = NotifyMessage.of(run(Status.PASSED, null), run(Status.FAILED, "x"), null, null);
        assertThat(m.event).isEqualTo(NotifyRule.Event.RECOVERED);
        assertThat(m.text(null)).contains("nightly-api recovered (PASSED)").contains("Report: /app/#/reports").doesNotContain("profile");
        assertThat(NotifyMessage.of(run(Status.SKIPPED, null), null, null, null)).isNull();
    }

    @Test
    void customTemplateIsOnePassAndNeverReExpandsValues() {
        RunRecord r = run(Status.FAILED, "boom {{runId}} ${secret:X} #set($a=1)");
        NotifyMessage m = NotifyMessage.of(r, null, details(1), null);
        String t = m.text("{{schedule}}|{{event}}|{{status}}|{{message}}|{{failedCount}}|{{reportUrl}}|{{profile}}|{{duration}}|{{ schedule }}|{{other}}");
        assertThat(t).isEqualTo("nightly-api|failed|FAILED|boom {{runId}} ${secret:X} #set($a=1)|1|/app/#/reports|staging|1 min 23 s|nightly-api|{{other}}");
        assertThat(m.subject("{{schedule}}\r\nBcc: x@y.z")).isEqualTo("nightly-api Bcc: x@y.z");
    }

    @Test
    void failedTestsAreCappedAndCounted() {
        NotifyMessage m = NotifyMessage.of(run(Status.FAILED, null), null, details(25), null);
        String t = m.text("{{failedTests}}");
        assertThat(t.split("\n")).hasSize(21);
        assertThat(t).endsWith("- … 5 more");
        assertThat(m.failedCount).isEqualTo(25);
    }

    @Test
    void registeredSecretsAndControlCharactersNeverReachAnyRendering() throws Exception {
        String secret = "notify-msg-secret-" + System.nanoTime();
        Redactor.register(secret);
        RunRecord r = run(Status.FAILED, "auth failed with " + secret + "\u0007\nnext");
        r.detail = "drop " + secret.substring(0, 14);   // a slice of the value
        RunDetails d = new RunDetails(List.of(new RunDetails.Failure("login " + secret, "token=" + secret)), secret, null);
        NotifyMessage m = NotifyMessage.of(r, null, d, null);
        for (String out : new String[] { m.text(null), m.text("{{message}} {{failedTests}} {{profile}} {{detail}}"), m.subject("{{message}}"),
                m.slackJson(null), m.teamsJson(null), m.webhookJson(null), m.webhookJson("{{failedTests}}") }) {
            assertThat(out).doesNotContain(secret).doesNotContain(secret.substring(0, 14)).doesNotContain("\u0007");
        }
        assertThat(m.message).isEqualTo("auth failed with ***  next");
    }

    @Test
    void slackEscapesValuesAndIsJson() throws Exception {
        RunRecord r = run(Status.FAILED, "<!channel> & <https://evil|click>");
        NotifyMessage m = NotifyMessage.of(r, null, null, "https://gatf.example.com");
        JsonNode j = OM.readTree(m.slackJson(null));
        String text = j.get("text").asText();
        assertThat(text).contains("&lt;!channel&gt; &amp; &lt;https://evil|click&gt;").doesNotContain("<!channel>").startsWith("*GATF: nightly-api failed");
        assertThat(OM.readTree(m.slackJson("{{message}}")).get("text").asText()).isEqualTo("&lt;!channel&gt; &amp; &lt;https://evil|click&gt;");
    }

    @Test
    void teamsIsAnAdaptiveCardWithOpenUrlActionsForAbsoluteLinksOnly() throws Exception {
        JsonNode j = OM.readTree(NotifyMessage.of(run(Status.FAILED, "x"), null, details(1), "https://gatf.example.com").teamsJson(null));
        assertThat(j.get("type").asText()).isEqualTo("message");
        JsonNode a = j.get("attachments").get(0);
        assertThat(a.get("contentType").asText()).isEqualTo("application/vnd.microsoft.card.adaptive");
        JsonNode card = a.get("content");
        assertThat(card.get("type").asText()).isEqualTo("AdaptiveCard");
        assertThat(card.get("body").get(0).get("color").asText()).isEqualTo("Attention");
        assertThat(card.get("actions")).hasSize(2);
        assertThat(card.get("actions").get(0).get("url").asText()).isEqualTo("https://gatf.example.com/app/#/reports");
        JsonNode rel = OM.readTree(NotifyMessage.of(run(Status.PASSED, null), run(Status.ERROR, null), null, null).teamsJson(null));
        assertThat(rel.get("attachments").get(0).get("content").has("actions")).isFalse();
        assertThat(rel.get("attachments").get(0).get("content").get("body").get(0).get("color").asText()).isEqualTo("Good");
    }

    @Test
    void webhookJsonCarriesEveryField() throws Exception {
        JsonNode j = OM.readTree(NotifyMessage.of(run(Status.FAILED, "2 testcases have failed"), null, details(2), null).webhookJson(null));
        assertThat(j.get("source").asText()).isEqualTo("gatf");
        assertThat(j.get("event").asText()).isEqualTo("failed");
        assertThat(j.get("status").asText()).isEqualTo("FAILED");
        assertThat(j.get("schedule").asText()).isEqualTo("nightly-api");
        assertThat(j.get("runId").asText()).isEqualTo("r42");
        assertThat(j.get("durationMs").asLong()).isEqualTo(83_500L);
        assertThat(j.get("profile").asText()).isEqualTo("staging");
        assertThat(j.get("failedCount").asInt()).isEqualTo(2);
        assertThat(j.get("failedTests").get(1).get("name").asText()).isEqualTo("orders.xml › create order 1");
        assertThat(j.get("links").get("report").asText()).isEqualTo("/app/#/reports");
        assertThat(j.get("text").asText()).contains("Failed tests (2)");
    }

    @Test
    void teamsValuesCannotAddLinksOrFormatting() throws Exception {
        RunRecord r = run(Status.FAILED, "**bold** see [here](https://evil.example)");
        RunDetails d = new RunDetails(List.of(new RunDetails.Failure("[Reset your password](https://evil.example)", "boom_x")), null, null);
        NotifyMessage m = NotifyMessage.of(r, null, d, null);
        for (String t : new String[] { null, "{{message}} {{failedTests}}" }) {
            String card = OM.readTree(m.teamsJson(t)).get("attachments").get(0).get("content").get("body").toString();
            assertThat(card).doesNotContain("[Reset your password](https://evil").doesNotContain("**bold**").doesNotContain("[here](");
        }
        assertThat(NotifyMessage.teamsEscape("[a](b) *c*")).isEqualTo("\\[a\\]\\(b\\) \\*c\\*");
    }
}
