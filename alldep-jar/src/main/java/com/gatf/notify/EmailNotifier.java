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
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import org.simplejavamail.api.email.Email;
import org.simplejavamail.api.email.EmailPopulatingBuilder;
import org.simplejavamail.api.mailer.Mailer;
import org.simplejavamail.api.mailer.config.TransportStrategy;
import org.simplejavamail.email.EmailBuilder;
import org.simplejavamail.mailer.MailerBuilder;

import com.gatf.secret.Redactor;

/**
 * Δ198: email notifier, on the same SMTP stack as {@code MailPlugin} (Simple Java Mail over Jakarta Mail). The SMTP
 * password is a secret reference resolved on each send; connect, read and write each time out after {@code timeoutMs}.
 * Subject, body and attachments are masked before they leave.
 */
final class EmailNotifier implements Notifier {

    private final NotifyConfig.NotifierSpec spec;
    private final File root;
    EmailNotifier(NotifyConfig.NotifierSpec spec, File root) {
        this.spec = spec;
        this.root = root;
    }

    static TransportStrategy strategy(String security) {
        switch (security == null ? "starttls" : security.toLowerCase(Locale.ROOT)) {
            case "tls": return TransportStrategy.SMTPS;
            case "none": return TransportStrategy.SMTP;
            default: return TransportStrategy.SMTP_TLS;
        }
    }

    /** The masked email for {@code m}. */
    Email email(NotifyMessage m) throws Exception {
        EmailPopulatingBuilder b = EmailBuilder.startingBlank()
                .from(spec.from)
                .withSubject(Redactor.mask(m.subject(spec.subject)))
                .withPlainText(Redactor.mask(m.text(spec.template)));
        for (String t : spec.to) b.to(t);
        if (spec.attachResults) {
            for (NotifyMessage.Attachment a : m.attachments) b.withAttachment(a.name, a.bytes(), a.contentType);
        }
        return b.buildEmail();
    }

    @Override
    public void send(NotifyMessage m, int timeoutMs) throws Exception {
        NotifyConfig.Smtp s = spec.smtp;
        String password = s.password == null ? null : NotifySecrets.expand(s.password, root);
        Email email = email(m);
        Mailer mailer = MailerBuilder
                .withSMTPServer(s.host, s.port, s.username, password)
                .withTransportStrategy(strategy(s.security))
                .withSessionTimeout(timeoutMs)
                .withTransportModeLoggingOnly(false)
                .buildMailer();
        try {
            mailer.sendMail(email).get(timeoutMs * 2L, TimeUnit.MILLISECONDS);
        } catch (ExecutionException e) {
            Throwable c = e.getCause() == null ? e : e.getCause();
            StringBuilder why = new StringBuilder(c.getClass().getSimpleName());
            for (Throwable t = c; t != null && why.length() < 400; t = t.getCause()) {
                if (t.getMessage() != null) why.append(": ").append(t.getMessage());
            }
            throw new java.io.IOException(Redactor.mask(why.toString()));
        } finally {
            try {
                mailer.shutdownConnectionPool();
            } catch (RuntimeException ignored) {
                // no pool without the batch module
            }
        }
    }
}
