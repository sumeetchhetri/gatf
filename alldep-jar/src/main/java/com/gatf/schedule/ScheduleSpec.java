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

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Δ197: one schedule from {@code gatf-schedules.json}: what to run (a suite: plugin type, config, files, filter) and what
 * starts it (a cron expression in a time zone, and/or triggers). Bound by Jackson with unknown properties refused, so a
 * typo fails at load instead of silently never firing.
 */
public class ScheduleSpec {

    static final Pattern ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,63}");

    /** Unique id; also the webhook path segment ({@code /trigger/<id>}). */
    public String id;
    /** Optional human label. */
    public String name;
    /** Off: the schedule is listed but nothing (cron, trigger or Run now) starts it. */
    public boolean enabled = true;
    /** Five-field cron expression or macro; optional when triggers are given. */
    public String cron;
    /** IANA time zone the cron expression is read in. */
    public String timezone = "UTC";
    /** {@code executor-api} (API and load suites) or {@code executor-sel} (seleasy UI suites). */
    public String pluginType = "executor-api";
    /** Config file relative to the server root (as in the console's config picker); empty = the default config. */
    public String config;
    /** Test files to run (as in the Execute view); empty = everything the config selects. */
    public List<String> files = new ArrayList<>();
    /** Optional test filter, the CLI's --grep / --grep-invert / --tag. */
    public String grep, grepInvert, tag;
    /** What a fire does while this schedule already has a run in flight. */
    public OverlapPolicy overlap = OverlapPolicy.SKIP;
    public Triggers triggers = new Triggers();

    public enum OverlapPolicy {
        /** Drop the fire and log it (history records it as SKIPPED). */
        SKIP,
        /** Keep at most one run waiting behind the running one; further fires are skipped. */
        QUEUE
    }

    public static class Triggers {
        public Webhook webhook;
        public FileDrop fileDrop;
        public GitRef gitRef;
    }

    public static class Webhook {
        /** Secret reference: {@code env:NAME}, {@code file:/path} or one {@code ${secret:…}} reference (env, file or Vault). A literal secret is refused. */
        public String secret;
        /** Also accept GitHub's {@code X-Hub-Signature-256} (HMAC over the body; replay guarded by {@code X-GitHub-Delivery}). */
        public boolean github;
    }

    public static class FileDrop {
        /** Watched directory (relative to the server root or absolute). */
        public String dir;
        /** File name glob, e.g. {@code *.ready}. */
        public String glob = "*";
        public int pollSeconds = 5;
    }

    public static class GitRef {
        /** Repository URL or path, as {@code git ls-remote} takes it. */
        public String repo;
        /** Branch or tag, e.g. {@code main} or {@code refs/tags/v1}. */
        public String ref = "main";
        public int pollSeconds = 60;
    }

    /** Problems with this spec, as human-readable lines; empty when valid. Does not resolve secrets. */
    public List<String> problems() {
        List<String> p = new ArrayList<>();
        String who = "schedule " + (id == null ? "(no id)" : "`" + id + "`");
        if (id == null || !ID.matcher(id).matches()) p.add(who + ": id must match " + ID.pattern());
        if (cron != null && !cron.trim().isEmpty()) {
            try {
                CronExpression.parse(cron);
            } catch (IllegalArgumentException e) {
                p.add(who + ": " + e.getMessage());
            }
        }
        try {
            ZoneId.of(timezone == null ? "" : timezone);
        } catch (RuntimeException e) {
            p.add(who + ": unknown timezone `" + timezone + "` (use an IANA name such as Asia/Kolkata)");
        }
        if (!"executor-api".equals(pluginType) && !"executor-sel".equals(pluginType)) {
            p.add(who + ": pluginType must be executor-api or executor-sel");
        }
        if (overlap == null) p.add(who + ": overlap must be SKIP or QUEUE");
        Triggers t = triggers == null ? new Triggers() : triggers;
        if ((cron == null || cron.trim().isEmpty()) && t.webhook == null && t.fileDrop == null && t.gitRef == null) {
            p.add(who + ": needs a cron expression or at least one trigger");
        }
        if (t.webhook != null && !SecretRef.isReference(t.webhook.secret)) {
            p.add(who + ": webhook.secret must be a reference (env:NAME, file:/path or ${secret:…}), never the secret itself");
        }
        if (t.fileDrop != null) {
            if (t.fileDrop.dir == null || t.fileDrop.dir.trim().isEmpty()) p.add(who + ": fileDrop.dir is required");
            if (t.fileDrop.pollSeconds < 1) p.add(who + ": fileDrop.pollSeconds must be at least 1");
            if (t.fileDrop.glob == null || t.fileDrop.glob.isEmpty()) p.add(who + ": fileDrop.glob must not be empty");
        }
        if (t.gitRef != null) {
            String why = GitRefPoller.checkArgs(t.gitRef.repo, t.gitRef.ref);
            if (why != null) p.add(who + ": gitRef " + why);
            if (t.gitRef.pollSeconds < 10) p.add(who + ": gitRef.pollSeconds must be at least 10");
        }
        return p;
    }

    /** The trigger kinds this schedule listens on, for listings. */
    public List<String> triggerKinds() {
        List<String> k = new ArrayList<>();
        if (cron != null && !cron.trim().isEmpty()) k.add("cron");
        if (triggers != null) {
            if (triggers.webhook != null) k.add("webhook");
            if (triggers.fileDrop != null) k.add("fileDrop");
            if (triggers.gitRef != null) k.add("gitRef");
        }
        return k;
    }
}
