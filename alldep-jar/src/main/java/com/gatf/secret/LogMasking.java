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
package com.gatf.secret;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.Appender;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.LoggerContext;
import org.apache.logging.log4j.core.appender.rewrite.RewriteAppender;
import org.apache.logging.log4j.core.appender.rewrite.RewritePolicy;
import org.apache.logging.log4j.core.config.AppenderRef;
import org.apache.logging.log4j.core.config.Configuration;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.impl.Log4jLogEvent;
import org.apache.logging.log4j.message.SimpleMessage;

/**
 * Δ174: masks secrets in every log line and on stdout/stderr. Installed once, when the first secret is registered:
 * <ul>
 * <li>each appender of each configured logger is fronted by a log4j {@link RewriteAppender} whose policy masks the
 * formatted message (and a thrown exception's text), so file and console appenders are covered even when they write
 * to the terminal directly (log4j {@code direct=true} bypasses {@code System.setOut});</li>
 * <li>{@code System.out} / {@code System.err} are wrapped with {@link Redactor#guard}.</li>
 * </ul>
 * Nothing is installed for a run without secret refs.
 */
public final class LogMasking {

    static final String PREFIX = "gatfSecretMask-";
    private static volatile boolean installed = false;
    private static volatile boolean armed = false;

    private LogMasking() {}

    /** Hook {@link #install} to the first {@link Redactor#register}. Idempotent. */
    public static synchronized void arm() {
        if (armed) return;
        armed = true;
        Redactor.onFirstRegister(LogMasking::install);
    }

    /**
     * Install now. Never throws. Stdout/stderr are wrapped once; log4j appenders not yet fronted are wrapped on every
     * call, so calling it again after a log4j reconfiguration covers the new appenders.
     */
    public static synchronized void install() {
        if (!installed) {
            installed = true;
            try {
                System.setOut(Redactor.guard(System.out));
                System.setErr(Redactor.guard(System.err));
            } catch (Throwable ignored) { }
        }
        try {
            wrapLog4j();
        } catch (Throwable ignored) {
            // a logging backend without log4j-core: stdout/stderr masking still applies
        }
    }

    static final RewritePolicy POLICY = new RewritePolicy() {
        @Override
        public LogEvent rewrite(LogEvent e) {
            if (!Redactor.active() || e.getMessage() == null) return e;
            String msg = e.getMessage().getFormattedMessage();
            String masked = Redactor.mask(msg);
            Throwable t = e.getThrown();
            String trace = null;
            if (t != null) {
                StringWriter sw = new StringWriter();
                t.printStackTrace(new PrintWriter(sw));
                String mt = Redactor.mask(sw.toString());
                if (!mt.equals(sw.toString())) trace = mt;
            }
            if (masked.equals(msg) && trace == null) return e;
            Log4jLogEvent.Builder b = new Log4jLogEvent.Builder(e).setMessage(new SimpleMessage(masked));
            if (trace != null) b.setThrown(null).setThrownProxy(null).setMessage(new SimpleMessage(masked + System.lineSeparator() + trace));
            return b.build();
        }
    };

    private static void wrapLog4j() {
        LoggerContext ctx = (LoggerContext) LogManager.getContext(false);
        Configuration cfg = ctx.getConfiguration();
        Map<String, Appender> wrappers = new HashMap<>();
        List<LoggerConfig> loggers = new ArrayList<>(cfg.getLoggers().values());
        if (!loggers.contains(cfg.getRootLogger())) loggers.add(cfg.getRootLogger());
        for (LoggerConfig lc : loggers) {
            Map<String, Appender> apps = new HashMap<>(lc.getAppenders());
            for (Map.Entry<String, Appender> a : apps.entrySet()) {
                if (a.getKey().startsWith(PREFIX)) continue;
                org.apache.logging.log4j.Level lvl = null;
                for (AppenderRef r : lc.getAppenderRefs()) if (r.getRef().equals(a.getKey())) lvl = r.getLevel();
                Appender w = wrappers.computeIfAbsent(a.getKey(), n -> {
                    Appender existing = cfg.getAppender(PREFIX + n);
                    if (existing != null) return existing;
                    Appender ra = RewriteAppender.createAppender(PREFIX + n, "true",
                            new AppenderRef[] { AppenderRef.createAppenderRef(n, null, null) }, cfg, POLICY, null);
                    ra.start();
                    cfg.addAppender(ra);
                    return ra;
                });
                lc.removeAppender(a.getKey());
                lc.addAppender(w, lvl, null);
            }
        }
        ctx.updateLoggers();
    }

    /** Tests only: the next {@link #install} wraps stdout/stderr again (the test swapped them). */
    static synchronized void reinstallForTest() { installed = false; }
}
