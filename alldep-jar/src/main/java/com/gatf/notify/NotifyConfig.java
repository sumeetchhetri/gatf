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

import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.gatf.secret.SecretException;
import com.gatf.secret.SecretRef;

/**
 * Δ198: {@code gatf-notify.json}, beside {@code gatf-schedules.json} in the server root. Bound by Jackson with unknown
 * properties refused, so a typo fails at load instead of silently never notifying. Webhook URLs, SMTP passwords and
 * sensitive headers must be {@code ${secret:...}} references (Δ174): a literal is refused.
 */
public class NotifyConfig {

    public static final String FILE = "gatf-notify.json";

    static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");
    /** The whole value is one reference, nothing around it. */
    static final Pattern WHOLE_REF = Pattern.compile("\\$\\{secret:([^}\\s]+)\\}");
    static final Pattern HEADER_NAME = Pattern.compile("[A-Za-z0-9!#$%&'*+.^_`|~-]{1,128}");
    /** Header names whose value is a credential: the value must be a reference. */
    static final Pattern SENSITIVE_HEADER = Pattern.compile("(?i).*(auth|token|key|secret|cookie|signature|password|session).*");
    static final Set<String> TYPES = Set.of("email", "slack", "teams", "webhook");
    static final Set<String> SECURITY = Set.of("none", "starttls", "tls");

    /** Prefix for the run's links ({@code /app/#/reports}), e.g. {@code https://gatf.example.com}. Empty: relative links. */
    public String baseUrl;
    /** Per call (connect + send), in seconds. */
    public int timeoutSeconds = 10;
    /** Further attempts after a failed one (timeouts, I/O errors, HTTP 429 and 5xx). */
    public int retries = 2;
    public List<NotifierSpec> notifiers = new ArrayList<>();

    public static class NotifierSpec {
        public String id;
        public boolean enabled = true;
        /** {@code email}, {@code slack}, {@code teams} or {@code webhook}. */
        public String type;
        /** Rules: {@code fail}, {@code recover}, {@code always}. */
        public List<String> on = new ArrayList<>(List.of("fail", "recover"));
        /** Schedule ids this notifier is for; empty = every schedule. */
        public List<String> schedules = new ArrayList<>();
        /** Slack, Teams and webhook: the URL, as a secret reference. */
        public String url;
        /** Webhook only: extra request headers; credential headers must be secret references. */
        public Map<String, String> headers = new LinkedHashMap<>();
        /** Message text template with {@code {{placeholders}}}; empty = the built-in layout. */
        public String template;
        /** Email only: subject template. */
        public String subject;
        /** Email only. */
        public Smtp smtp;
        public String from;
        public List<String> to = new ArrayList<>();
        /** Email only: attach the run's results files when the run wrote them. */
        public boolean attachResults;
    }

    public static class Smtp {
        public String host;
        public int port = 587;
        /** {@code starttls} (required STARTTLS), {@code tls} (SMTPS) or {@code none}. */
        public String security = "starttls";
        public String username;
        /** A secret reference. */
        public String password;
    }

    /** Parses and validates a notify file; throws with every problem listed. */
    public static NotifyConfig read(File f) throws IOException {
        ObjectMapper om = new ObjectMapper().configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, true);
        NotifyConfig c;
        try {
            c = om.readValue(f, NotifyConfig.class);
        } catch (IOException e) {
            throw new IOException(f.getName() + ": " + describe(e));
        }
        if (c == null || c.notifiers == null) throw new IOException(f.getName() + ": no \"notifiers\" array");
        List<String> p = c.problems();
        if (!p.isEmpty()) throw new IOException(f.getName() + ": " + String.join("; ", p));
        return c;
    }

    /** Problems with the whole file, as human-readable lines; empty when valid. Does not resolve secrets. */
    public List<String> problems() {
        List<String> p = new ArrayList<>();
        if (timeoutSeconds < 1 || timeoutSeconds > 120) p.add("timeoutSeconds must be 1..120");
        if (retries < 0 || retries > 5) p.add("retries must be 0..5");
        if (baseUrl != null && !baseUrl.isEmpty()) {
            String why = httpUrlProblem(baseUrl);
            if (why != null) p.add("baseUrl " + why);
        }
        Set<String> ids = new HashSet<>();
        for (NotifierSpec n : notifiers) {
            if (n == null) {
                p.add("a notifier entry is null");
                continue;
            }
            p.addAll(problems(n));
            if (n.id != null && !ids.add(n.id)) p.add("duplicate notifier id `" + n.id + "`");
        }
        return p;
    }

    static List<String> problems(NotifierSpec n) {
        List<String> p = new ArrayList<>();
        String who = "notifier " + (n.id == null ? "(no id)" : "`" + n.id + "`");
        if (n.id == null || !ID.matcher(n.id).matches()) p.add(who + ": id must match " + ID.pattern());
        String type = n.type == null ? "" : n.type;
        if (!TYPES.contains(type)) {
            p.add(who + ": type must be email, slack, teams or webhook");
            return p;
        }
        if (n.on == null || n.on.isEmpty()) p.add(who + ": on needs at least one of fail, recover, always");
        else for (String r : n.on) {
            if (NotifyRule.parse(r) == null) p.add(who + ": unknown rule `" + r + "` (use fail, recover or always)");
        }
        if (n.schedules != null) for (String s : n.schedules) {
            if (s == null || !ID.matcher(s).matches()) p.add(who + ": schedules lists an invalid id");
        }
        String bad = NotifyMessage.unknownPlaceholder(n.template);
        if (bad != null) p.add(who + ": template has unknown placeholder {{" + bad + "}}");
        bad = NotifyMessage.unknownPlaceholder(n.subject);
        if (bad != null) p.add(who + ": subject has unknown placeholder {{" + bad + "}}");
        boolean email = "email".equals(type);
        if (email) {
            if (n.url != null) p.add(who + ": url is not used by email (use smtp)");
            if (n.headers != null && !n.headers.isEmpty()) p.add(who + ": headers are for webhook notifiers only");
            if (n.smtp == null) p.add(who + ": smtp is required");
            else {
                if (blank(n.smtp.host)) p.add(who + ": smtp.host is required");
                else if (!n.smtp.host.matches("[A-Za-z0-9.:\\[\\]-]{1,253}")) p.add(who + ": smtp.host is not a host name");
                if (n.smtp.port < 1 || n.smtp.port > 65535) p.add(who + ": smtp.port must be 1..65535");
                if (n.smtp.security == null || !SECURITY.contains(n.smtp.security.toLowerCase(Locale.ROOT))) {
                    p.add(who + ": smtp.security must be starttls, tls or none");
                }
                if (n.smtp.password != null && refProblem(n.smtp.password) != null) {
                    p.add(who + ": smtp.password " + refProblem(n.smtp.password));
                }
                if (n.smtp.password != null && blank(n.smtp.username)) p.add(who + ": smtp.password needs smtp.username");
            }
            if (blank(n.from) || !mailbox(n.from)) p.add(who + ": from must be an email address");
            if (n.to == null || n.to.isEmpty()) p.add(who + ": to needs at least one address");
            else for (String t : n.to) {
                if (blank(t) || !mailbox(t)) p.add(who + ": to has an invalid address");
            }
        } else {
            if (n.smtp != null || n.from != null || (n.to != null && !n.to.isEmpty()) || n.subject != null || n.attachResults) {
                p.add(who + ": smtp, from, to, subject and attachResults are for email notifiers only");
            }
            if (n.url == null) p.add(who + ": url is required (a secret reference such as ${secret:SLACK_WEBHOOK_URL})");
            else if (refProblem(n.url) != null) p.add(who + ": url " + refProblem(n.url));
            if (n.headers != null && !n.headers.isEmpty()) {
                if (!"webhook".equals(type)) p.add(who + ": headers are for webhook notifiers only");
                for (Map.Entry<String, String> h : n.headers.entrySet()) {
                    String k = h.getKey(), v = h.getValue();
                    if (k == null || !HEADER_NAME.matcher(k).matches()) {
                        p.add(who + ": invalid header name");
                        continue;
                    }
                    if (v == null || v.indexOf('\r') >= 0 || v.indexOf('\n') >= 0) p.add(who + ": header " + k + " has an invalid value");
                    else if (SENSITIVE_HEADER.matcher(k).matches() && !embedsOnlyRefs(v)) {
                        p.add(who + ": header " + k + " carries a credential: its value must use ${secret:...} references");
                    }
                }
            }
        }
        return p;
    }

    /** Null when {@code v} is exactly one well-formed secret reference; otherwise why not. */
    static String refProblem(String v) {
        Matcher m = WHOLE_REF.matcher(v == null ? "" : v);
        if (!m.matches()) return "must be a secret reference (${secret:NAME}, ${secret:file:PATH} or ${secret:vault:MOUNT/PATH#KEY}), never the value itself";
        try {
            SecretRef.parse(m.group(1));
            return null;
        } catch (SecretException e) {
            return "is not a valid secret reference";
        }
    }

    /** A credential header such as {@code Bearer ${secret:TOKEN}}: at least one reference, and every reference parses. */
    static boolean embedsOnlyRefs(String v) {
        List<String> bodies = SecretRef.bodies(v);
        if (bodies.isEmpty()) return false;
        try {
            for (String b : bodies) SecretRef.parse(b);
        } catch (SecretException e) {
            return false;
        }
        return true;
    }

    /** Null when {@code u} is an absolute http(s) URL with a host and no user info; otherwise why not. */
    static String httpUrlProblem(String u) {
        try {
            URI uri = new URI(u);
            String s = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase(Locale.ROOT);
            if (!s.equals("http") && !s.equals("https")) return "must be an http or https URL";
            if (uri.getHost() == null) return "has no host";
            if (uri.getRawUserInfo() != null) return "must not carry credentials";
            return null;
        } catch (Exception e) {
            return "is not a URL";
        }
    }

    static boolean mailbox(String a) {
        return a.length() <= 254 && a.matches("[^@\\s<>\"(),;:\\\\\\[\\]]+@[A-Za-z0-9.-]+");
    }

    private static boolean blank(String s) {
        return s == null || s.trim().isEmpty();
    }

    /**
     * Where and what kind of mistake, never the offending value: Jackson's own message quotes the value, and a value in
     * the wrong field may be a literal secret that is not registered with the redactor yet.
     */
    static String describe(IOException e) {
        String at = "";
        if (e instanceof com.fasterxml.jackson.core.JsonProcessingException) {
            com.fasterxml.jackson.core.JsonLocation l = ((com.fasterxml.jackson.core.JsonProcessingException) e).getLocation();
            if (l != null && l.getLineNr() > 0) at = " at line " + l.getLineNr() + ", column " + l.getColumnNr();
        }
        if (e instanceof com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException) {
            String name = ((com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException) e).getPropertyName();
            return "unknown field `" + (name != null && name.matches("[A-Za-z0-9_.-]{1,64}") ? name : "?") + "`" + at;
        }
        if (e instanceof com.fasterxml.jackson.databind.JsonMappingException) {
            StringBuilder path = new StringBuilder();
            for (com.fasterxml.jackson.databind.JsonMappingException.Reference r : ((com.fasterxml.jackson.databind.JsonMappingException) e).getPath()) {
                if (r.getFieldName() != null && r.getFieldName().matches("[A-Za-z0-9_.-]{1,64}")) path.append(path.length() > 0 ? "." : "").append(r.getFieldName());
                else if (r.getIndex() >= 0) path.append('[').append(r.getIndex()).append(']');
            }
            return "wrong type or value" + (path.length() > 0 ? " for `" + path + "`" : "") + at;
        }
        if (e instanceof com.fasterxml.jackson.core.JsonProcessingException) return "not valid JSON" + at;
        return "cannot be read (" + e.getClass().getSimpleName() + ")";
    }
}
