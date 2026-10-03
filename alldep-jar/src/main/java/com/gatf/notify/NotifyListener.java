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
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

import com.gatf.schedule.RunListener;
import com.gatf.schedule.RunRecord;

/**
 * Δ198: the Δ197 {@link RunListener} that sends notifications. For each finished run it works out the event (failed,
 * recovered, passed), picks the notifiers whose rules and schedule list match, builds one message and hands each
 * delivery to the {@link NotifyDispatcher}. It returns at once and never throws, so the run and the other listeners are
 * never held up or failed by a notifier.
 */
public final class NotifyListener implements RunListener {

    private final NotifyConfig config;
    private final Function<RunRecord, RunDetails> details;
    private final NotifyDispatcher dispatcher;
    private final Map<String, Notifier> notifiers = new LinkedHashMap<>();

    NotifyListener(NotifyConfig config, File root, Function<RunRecord, RunDetails> details, NotifyDispatcher dispatcher) {
        this(config, details, dispatcher, spec -> create(spec, root));
    }

    NotifyListener(NotifyConfig config, Function<RunRecord, RunDetails> details, NotifyDispatcher dispatcher,
            Function<NotifyConfig.NotifierSpec, Notifier> factory) {
        this.config = config;
        this.details = details;
        this.dispatcher = dispatcher;
        for (NotifyConfig.NotifierSpec s : config.notifiers) {
            if (s.enabled) notifiers.put(s.id, factory.apply(s));
        }
    }

    static Notifier create(NotifyConfig.NotifierSpec s, File root) {
        switch (s.type) {
            case "email": return new EmailNotifier(s, root);
            case "slack": return new HttpNotifier(HttpNotifier.Kind.SLACK, s, root);
            case "teams": return new HttpNotifier(HttpNotifier.Kind.TEAMS, s, root);
            default: return new HttpNotifier(HttpNotifier.Kind.WEBHOOK, s, root);
        }
    }

    /** The enabled notifiers that {@code run} goes to: rule matches the event, and the schedule is listed (or none are). */
    List<NotifyConfig.NotifierSpec> targets(RunRecord run, NotifyRule.Event e) {
        List<NotifyConfig.NotifierSpec> out = new ArrayList<>();
        if (e == null) return out;
        for (NotifyConfig.NotifierSpec s : config.notifiers) {
            if (!s.enabled || !NotifyRule.any(s.on, e)) continue;
            if (s.schedules != null && !s.schedules.isEmpty() && !s.schedules.contains(run.scheduleId)) continue;
            out.add(s);
        }
        return out;
    }

    @Override
    public void runFinished(RunRecord run, RunRecord previous) {
        try {
            NotifyRule.Event e = NotifyRule.classify(run, previous);
            List<NotifyConfig.NotifierSpec> to = targets(run, e);
            if (to.isEmpty()) return;
            RunDetails d;
            try {
                d = details == null ? null : details.apply(run);
            } catch (RuntimeException ex) {
                dispatcher.log("run " + run.id + ": no test details (" + ex.getClass().getSimpleName() + ")");
                d = null;
            }
            boolean attach = to.stream().anyMatch(s -> s.attachResults);
            NotifyMessage m = NotifyMessage.of(run, previous, d, config.baseUrl, attach);
            for (NotifyConfig.NotifierSpec s : to) dispatcher.submit(s.id, notifiers.get(s.id), m);
        } catch (Throwable t) {
            dispatcher.log("run " + (run == null ? "?" : run.id) + ": notifications not sent (" + t + ")");
        }
    }

    /** Waits until everything queued so far has been sent or given up (tests). */
    boolean drain(long ms) {
        return dispatcher.drain(ms);
    }

    void shutdown() {
        dispatcher.shutdown(0);
    }

    /** For callers that only have the listener (tests, the server log). */
    Consumer<String> logger() {
        return dispatcher::log;
    }
}
