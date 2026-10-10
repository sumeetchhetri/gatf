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
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

import com.gatf.secret.Redactor;

/**
 * Δ198: Slack, Microsoft Teams and generic webhook notifiers: one JSON {@code POST} to a URL that is a secret reference.
 * Redirects are not followed (the body would go somewhere the file did not name). 2xx is success; 408, 429 and 5xx are
 * retried by the dispatcher; any other status is permanent. Neither the URL nor the response body is ever logged.
 */
final class HttpNotifier implements Notifier {

    enum Kind { SLACK, TEAMS, WEBHOOK }

    private final Kind kind;
    private final NotifyConfig.NotifierSpec spec;
    private final File root;

    HttpNotifier(Kind kind, NotifyConfig.NotifierSpec spec, File root) {
        this.kind = kind;
        this.spec = spec;
        this.root = root;
    }

    /** The masked JSON body for {@code m}. */
    String body(NotifyMessage m) {
        switch (kind) {
            case SLACK: return Redactor.maskJson(m.slackJson(spec.template));
            case TEAMS: return Redactor.maskJson(m.teamsJson(spec.template));
            default: return Redactor.maskJson(m.webhookJson(spec.template));
        }
    }

    @Override
    public void send(NotifyMessage m, int timeoutMs) throws Exception {
        String url = NotifySecrets.expand(spec.url, root).trim();
        String why = NotifyConfig.httpUrlProblem(url);
        if (why != null) throw new Permanent("the url from " + spec.url + " " + why);
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url))
                .timeout(Duration.ofMillis(timeoutMs))
                .header("Content-Type", "application/json; charset=utf-8")
                .header("User-Agent", "gatf-notify")
                .POST(HttpRequest.BodyPublishers.ofString(body(m), StandardCharsets.UTF_8));
        if (kind == Kind.WEBHOOK && spec.headers != null) {
            for (Map.Entry<String, String> h : spec.headers.entrySet()) {
                try {
                    rb.header(h.getKey(), NotifySecrets.expand(h.getValue(), root));
                } catch (IllegalArgumentException e) {
                    throw new Permanent("header " + h.getKey() + " is not allowed");   // restricted (Host, Content-Length, ...)
                }
            }
        }
        HttpClient client = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeoutMs))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        HttpResponse<Void> r;
        try {
            r = client.send(rb.build(), HttpResponse.BodyHandlers.discarding());
        } catch (IOException e) {
            throw new IOException(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": " + Redactor.mask(e.getMessage())));
        } finally {
            client.shutdownNow();   // its selector thread; also ends a call the dispatcher gave up on
        }
        int s = r.statusCode();
        if (s >= 200 && s < 300) return;
        if (s == 408 || s == 429 || s >= 500) throw new IOException("HTTP " + s);
        throw new Permanent("HTTP " + s);
    }
}
