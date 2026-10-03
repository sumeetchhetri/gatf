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

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.UnaryOperator;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.gatf.schedule.RunRecord;
import com.gatf.secret.Redactor;

/**
 * Δ198: one notification, built from a finished run, and its renderings: plain text (email, webhook {@code text}), Slack,
 * Microsoft Teams (an Adaptive Card, as Teams workflow webhooks take it) and the generic webhook JSON.
 *
 * <p>Every value is passed through {@link Redactor#mask} and stripped of control characters when the message is built,
 * and every rendering is masked again ({@link Redactor#mask} / {@link Redactor#maskJson}) by the notifier that sends it.
 * Templates are plain {@code {{placeholder}}} substitution in one pass: a value is never read as a template (no Velocity).
 */
public final class NotifyMessage {

    /** The placeholders a {@code template} or {@code subject} may use. */
    public static final Set<String> PLACEHOLDERS = Set.of("event", "status", "schedule", "runId", "trigger", "detail", "duration",
            "message", "profile", "failedCount", "failedTests", "links", "reportUrl", "historyUrl");
    static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z]+)\\s*\\}\\}");
    /** At most this many failed tests are listed; the rest are counted. */
    static final int MAX_FAILED = 20;
    static final String DEFAULT_SUBJECT = "[GATF] {{schedule}} {{event}}";
    private static final ObjectMapper OM = new ObjectMapper();

    public final NotifyRule.Event event;
    public final String status, schedule, runId, trigger, detail, message, profile;
    public final Long durationMs;
    public final List<RunDetails.Failure> failedTests;
    public final int failedCount;
    /** Label → URL ({@code report}, {@code history}); absolute when the config has a {@code baseUrl}. */
    public final Map<String, String> links;
    /** The run's results files, read (and masked) when the run finished; empty unless asked for. */
    public final List<Attachment> attachments;

    /** A file snapshot: later runs may overwrite the file before the message is sent. */
    public static final class Attachment {
        public final String name, contentType;
        final byte[] bytes;

        Attachment(String name, String contentType, byte[] bytes) {
            this.name = name;
            this.contentType = contentType;
            this.bytes = bytes;
        }

        public byte[] bytes() {
            return bytes.clone();
        }
    }

    private NotifyMessage(NotifyRule.Event event, RunRecord run, RunDetails d, String baseUrl, boolean attach) {
        this.event = event;
        this.status = run.status == null ? "" : run.status.name();
        this.schedule = v(run.scheduleId, 64);
        this.runId = v(run.id, 64);
        this.trigger = run.trigger == null ? "" : run.trigger.name().toLowerCase(Locale.ROOT).replace('_', '-');
        this.detail = v(run.detail, 200);
        this.message = v(run.message, 500);
        this.profile = v(d.profile, 64);
        this.durationMs = run.durationMs;
        List<RunDetails.Failure> f = new ArrayList<>();
        for (RunDetails.Failure x : d.failedTests) {
            if (f.size() == MAX_FAILED) break;
            f.add(new RunDetails.Failure(v(x.name, 200), v(firstLine(x.error), 300)));
        }
        this.failedTests = Collections.unmodifiableList(f);
        this.failedCount = d.failedTests.size();
        Map<String, String> l = new LinkedHashMap<>();
        String base = baseUrl == null ? "" : baseUrl.replaceAll("/+$", "");
        if (run.links != null) {
            String r = run.links.get("reports"), h = run.links.get("history");
            if (r != null) l.put("report", v(base + r, 500));
            if (h != null) l.put("history", v(base + h, 500));
        }
        this.links = Collections.unmodifiableMap(l);
        List<Attachment> a = new ArrayList<>();
        if (attach) {
            for (java.io.File file : d.attachments) {
                try {
                    if (!file.isFile() || file.length() > RunDetails.MAX_FILE_BYTES) continue;
                    boolean json = file.getName().endsWith(".json");
                    byte[] b = Redactor.maskBytes(java.nio.file.Files.readAllBytes(file.toPath()), json);
                    a.add(new Attachment(file.getName(), json ? "application/json" : "application/xml", b));
                } catch (java.io.IOException | RuntimeException e) {
                    // an unreadable results file is left out
                }
            }
        }
        this.attachments = Collections.unmodifiableList(a);
    }

    /** The message for a finished run, or null when the run has not finished. */
    public static NotifyMessage of(RunRecord run, RunRecord previous, RunDetails details, String baseUrl) {
        return of(run, previous, details, baseUrl, false);
    }

    /** As above; {@code attach}: snapshot the results files now (an email notifier attaches them). */
    public static NotifyMessage of(RunRecord run, RunRecord previous, RunDetails details, String baseUrl, boolean attach) {
        NotifyRule.Event e = NotifyRule.classify(run, previous);
        if (e == null) return null;
        return new NotifyMessage(e, run, details == null ? RunDetails.empty() : details, baseUrl, attach);
    }

    /** The first placeholder in {@code template} that is not one of {@link #PLACEHOLDERS}; null if none (or no template). */
    public static String unknownPlaceholder(String template) {
        if (template == null) return null;
        Matcher m = PLACEHOLDER.matcher(template);
        while (m.find()) {
            if (!PLACEHOLDERS.contains(m.group(1))) return m.group(1);
        }
        return null;
    }

    // ---- values ------------------------------------------------------------------------------------------------------

    public String title() {
        return "GATF: " + (schedule.isEmpty() ? "schedule" : schedule) + " " + event.word;
    }

    public String duration() {
        if (durationMs == null) return "";
        long ms = durationMs;
        if (ms < 60_000) return String.format(Locale.ROOT, "%.1f s", ms / 1000.0);
        long s = ms / 1000;
        return s / 60 + " min " + s % 60 + " s";
    }

    String value(String name, UnaryOperator<String> esc) {
        switch (name) {
            case "event": return event.word;
            case "status": return status;
            case "schedule": return esc.apply(schedule);
            case "runId": return esc.apply(runId);
            case "trigger": return trigger;
            case "detail": return esc.apply(detail);
            case "duration": return duration();
            case "message": return esc.apply(message);
            case "profile": return esc.apply(profile);
            case "failedCount": return String.valueOf(failedCount);
            case "failedTests": {
                StringBuilder b = new StringBuilder();
                for (RunDetails.Failure f : failedTests) {
                    if (b.length() > 0) b.append('\n');
                    b.append("- ").append(esc.apply(f.name));
                    if (!f.error.isEmpty()) b.append(": ").append(esc.apply(f.error));
                }
                if (failedCount > failedTests.size()) b.append("\n- … ").append(failedCount - failedTests.size()).append(" more");
                return b.toString();
            }
            case "links": {
                StringBuilder b = new StringBuilder();
                for (Map.Entry<String, String> e : links.entrySet()) {
                    if (b.length() > 0) b.append('\n');
                    b.append(cap(e.getKey())).append(": ").append(esc.apply(e.getValue()));
                }
                return b.toString();
            }
            case "reportUrl": return esc.apply(links.getOrDefault("report", ""));
            case "historyUrl": return esc.apply(links.getOrDefault("history", ""));
            default: return "";
        }
    }

    /** One-pass substitution: a substituted value is never scanned again. */
    String render(String template, UnaryOperator<String> esc) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuffer b = new StringBuffer();
        while (m.find()) {
            String k = m.group(1);
            m.appendReplacement(b, Matcher.quoteReplacement(PLACEHOLDERS.contains(k) ? value(k, esc) : m.group()));
        }
        m.appendTail(b);
        return b.toString();
    }

    // ---- renderings --------------------------------------------------------------------------------------------------

    /** Plain text: the template if given, else the built-in layout. */
    public String text(String template) {
        if (template != null && !template.isEmpty()) return render(template, UnaryOperator.identity());
        return layout(UnaryOperator.identity(), "", "");
    }

    /** One line (email subject): line breaks become spaces. */
    public String subject(String template) {
        String s = render(template == null || template.isEmpty() ? DEFAULT_SUBJECT : template, UnaryOperator.identity());
        return s.replaceAll("[\\r\\n\\t]+", " ").trim();
    }

    private String layout(UnaryOperator<String> esc, String bold, String code) {
        StringBuilder b = new StringBuilder();
        b.append(bold).append(esc.apply(title())).append(" (").append(status).append(')').append(bold).append('\n');
        b.append("Run ").append(code).append(esc.apply(runId)).append(code).append(" · ").append(trigger);
        if (!detail.isEmpty()) b.append(" ").append(esc.apply(detail));
        if (durationMs != null) b.append(" · ").append(duration());
        if (!profile.isEmpty()) b.append(" · profile ").append(esc.apply(profile));
        b.append('\n');
        if (!message.isEmpty()) b.append(esc.apply(message)).append('\n');
        if (failedCount > 0) b.append("Failed tests (").append(failedCount).append("):\n").append(value("failedTests", esc)).append('\n');
        if (!links.isEmpty()) b.append(value("links", esc)).append('\n');
        return b.toString();
    }

    /** Slack incoming webhook body: {@code {"text": ...}} in Slack's mrkdwn, with {@code & < >} escaped in values. */
    public String slackJson(String template) {
        String t = template != null && !template.isEmpty() ? render(template, NotifyMessage::slackEscape)
                : layout(NotifyMessage::slackEscape, "*", "`");
        ObjectNode o = OM.createObjectNode();
        o.put("text", t);
        return o.toString();
    }

    /** Microsoft Teams workflow webhook body: a message with one Adaptive Card (1.4). */
    public String teamsJson(String template) {
        ObjectNode card = OM.createObjectNode();
        card.put("$schema", "http://adaptivecards.io/schemas/adaptive-card.json");
        card.put("type", "AdaptiveCard");
        card.put("version", "1.4");
        ArrayNode body = card.putArray("body");
        ObjectNode head = body.addObject();
        head.put("type", "TextBlock").put("size", "Medium").put("weight", "Bolder").put("wrap", true).put("text", teamsEscape(title()))
                .put("color", event == NotifyRule.Event.FAILED ? "Attention" : "Good");
        if (template != null && !template.isEmpty()) {
            body.addObject().put("type", "TextBlock").put("wrap", true).put("text", render(template, NotifyMessage::teamsEscape));
        } else {
            ArrayNode facts = body.addObject().put("type", "FactSet").putArray("facts");
            fact(facts, "Status", status);
            fact(facts, "Run", teamsEscape(runId));
            fact(facts, "Trigger", teamsEscape(detail.isEmpty() ? trigger : trigger + " " + detail));
            if (durationMs != null) fact(facts, "Duration", duration());
            if (!profile.isEmpty()) fact(facts, "Profile", teamsEscape(profile));
            if (!message.isEmpty()) body.addObject().put("type", "TextBlock").put("wrap", true).put("text", teamsEscape(message));
            if (failedCount > 0) {
                body.addObject().put("type", "TextBlock").put("wrap", true).put("weight", "Bolder").put("text", "Failed tests (" + failedCount + ")");
                body.addObject().put("type", "TextBlock").put("wrap", true).put("text", value("failedTests", NotifyMessage::teamsEscape));
            }
        }
        ArrayNode actions = OM.createArrayNode();
        for (Map.Entry<String, String> e : links.entrySet()) {
            if (NotifyConfig.httpUrlProblem(e.getValue()) == null) {
                actions.addObject().put("type", "Action.OpenUrl").put("title", "Open " + e.getKey()).put("url", e.getValue());
            }
        }
        if (actions.size() > 0) card.set("actions", actions);
        ObjectNode msg = OM.createObjectNode();
        msg.put("type", "message");
        ObjectNode att = msg.putArray("attachments").addObject();
        att.put("contentType", "application/vnd.microsoft.card.adaptive");
        att.putNull("contentUrl");
        att.set("content", card);
        return msg.toString();
    }

    /** Generic webhook body: every field, plus {@code text} (the template or the built-in layout). */
    public String webhookJson(String template) {
        ObjectNode o = OM.createObjectNode();
        o.put("source", "gatf");
        o.put("event", event.word);
        o.put("status", status);
        o.put("schedule", schedule);
        o.put("runId", runId);
        o.put("trigger", trigger);
        o.put("detail", detail);
        if (durationMs == null) o.putNull("durationMs");
        else o.put("durationMs", durationMs);
        o.put("message", message);
        if (profile.isEmpty()) o.putNull("profile");
        else o.put("profile", profile);
        o.put("failedCount", failedCount);
        ArrayNode ft = o.putArray("failedTests");
        for (RunDetails.Failure f : failedTests) ft.addObject().put("name", f.name).put("error", f.error);
        ObjectNode l = o.putObject("links");
        for (Map.Entry<String, String> e : links.entrySet()) l.put(e.getKey(), e.getValue());
        o.put("text", text(template));
        return o.toString();
    }

    // ---- helpers -----------------------------------------------------------------------------------------------------

    private static void fact(ArrayNode facts, String t, String v) {
        facts.addObject().put("title", t).put("value", v);
    }

    /**
     * Adaptive Card text is Markdown: values are backslash-escaped so a test name cannot add a link or formatting.
     */
    static String teamsEscape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if ("\\`*_[]()<>~#|".indexOf(c) >= 0) b.append('\\');
            b.append(c);
        }
        return b.toString();
    }

    static String slackEscape(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    /** Masked, control characters replaced, clipped. Never null. */
    static String v(String s, int max) {
        if (s == null) return "";
        String m = Redactor.mask(s);
        StringBuilder b = new StringBuilder(Math.min(m.length(), max + 1));
        for (int i = 0; i < m.length() && b.length() < max; i++) {
            char c = m.charAt(i);
            b.append(Character.isISOControl(c) || c == ' ' || c == ' ' ? ' ' : c);
        }
        if (m.length() > max) b.setCharAt(max - 1, '…');
        return b.toString().trim();
    }

    private static String firstLine(String s) {
        if (s == null) return null;
        String t = s.trim();
        int n = t.indexOf('\n');
        return n < 0 ? t : t.substring(0, n).trim();
    }

    private static String cap(String s) {
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
