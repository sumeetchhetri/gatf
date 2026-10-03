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
import java.util.function.Consumer;
import java.util.function.Function;

import com.gatf.schedule.RunRecord;
import com.gatf.schedule.Scheduler;
import com.gatf.secret.Redactor;

/**
 * Δ198: loads {@value NotifyConfig#FILE} from the server root and registers a {@link NotifyListener} with the Δ197
 * {@link Scheduler} ({@link Scheduler#addListener}). Opt-in: without the file nothing changes. A bad file is logged and
 * no notifications are sent; it never stops the server or the schedules.
 */
public final class NotifyService {

    private static volatile boolean active;

    private NotifyService() {}

    /** True once a listener is registered: scheduled runs then write their CI results for the messages. */
    public static boolean active() {
        return active;
    }

    /**
     * @return the registered listener, or null (no file, a bad file, or no scheduler)
     */
    public static NotifyListener attach(Scheduler scheduler, File root, Function<RunRecord, RunDetails> details, Consumer<String> log) {
        if (root == null) return null;
        File f = new File(root, NotifyConfig.FILE);
        if (!f.isFile()) return null;
        if (scheduler == null) {
            log.accept("[notify] " + NotifyConfig.FILE + " found, but no schedules are running: nothing will be sent");
            return null;
        }
        NotifyConfig c;
        try {
            c = NotifyConfig.read(f);
        } catch (IOException | RuntimeException e) {
            log.accept("[notify] not started: " + NotifyDispatcher.clean(Redactor.mask(String.valueOf(e.getMessage()))));
            return null;
        }
        NotifyDispatcher d = new NotifyDispatcher(c.timeoutSeconds * 1000, c.retries, log);
        NotifyListener l = new NotifyListener(c, root, details, d);
        preflight(c, root, d);
        scheduler.addListener(l);
        active = true;
        long on = c.notifiers.stream().filter(n -> n.enabled).count();
        d.log("started " + on + " notifier(s) from " + f.getName());
        return l;
    }

    /** Resolve every reference once now, so a missing env var shows in the log at start instead of at the first failure. */
    static void preflight(NotifyConfig c, File root, NotifyDispatcher d) {
        for (NotifyConfig.NotifierSpec n : c.notifiers) {
            if (!n.enabled) continue;
            try {
                if (n.url != null) NotifySecrets.expand(n.url, root);
                if (n.smtp != null && n.smtp.password != null) NotifySecrets.expand(n.smtp.password, root);
                if (n.headers != null) for (String v : n.headers.values()) NotifySecrets.expand(v, root);
            } catch (Notifier.Permanent e) {
                d.log("notifier " + n.id + ": " + e.getMessage() + " (it will fail until this is fixed)");
            } catch (RuntimeException e) {
                d.log("notifier " + n.id + ": cannot resolve its secrets (" + e.getClass().getSimpleName() + ")");
            }
        }
    }
}
