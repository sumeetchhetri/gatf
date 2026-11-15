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
package com.gatf.ui;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.Map;

import com.gatf.ui.http.Method;
import com.gatf.ui.http.GatfHttpHandler;
import com.gatf.ui.http.GatfRequest;
import com.gatf.ui.http.GatfResponse;
import com.gatf.ui.http.HttpStatus;

import com.gatf.schedule.RunRecord;
import com.gatf.schedule.ScheduleService;
import com.gatf.schedule.Scheduler;

/**
 * Δ197: the signed webhook trigger, {@code POST /trigger/<scheduleId>}. Its authentication is the HMAC signature
 * (see {@link com.gatf.schedule.WebhookVerifier}), not the console login, so CI systems and git hosts can call it; it sets
 * no CORS headers. Bodies over 1 MiB answer 413. An unknown schedule, a schedule without a webhook, and a bad, missing,
 * stale or replayed signature all answer 401. The Δ188 guard already wraps this route ({@code UiGuard.guardAll}: Host rule
 * only, Δ197a); the signature check stays in {@code WebhookVerifier}, which is stricter than
 * {@code UiGuard.guardWebhook} (timestamp window, replay refusal, GitHub scheme), so it is not swapped for it (Δ240b).
 */
public class GatfTriggerHandler implements GatfHttpHandler {

    static final int MAX_BODY = 1 << 20;

    private final ScheduleService schedules;

    public GatfTriggerHandler(ScheduleService schedules) {
        this.schedules = schedules;
    }

    @Override
    public void service(GatfRequest request, GatfResponse response) throws Exception {
        response.setHeader("Cache-Control", "no-store");
        if (!request.getMethod().equals(Method.POST)) {
            response.setHeader("Allow", "POST");
            GatfScheduleHandler.writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, GatfScheduleHandler.err("use POST"));
            return;
        }
        if (!schedules.enabled()) {
            GatfScheduleHandler.writeJson(response, HttpStatus.SERVICE_UNAVAILABLE_503, GatfScheduleHandler.err("schedules are not enabled"));
            return;
        }
        String uri = request.getRequestURI();
        String scheduleId = uri.startsWith("/trigger/") ? uri.substring("/trigger/".length()) : "";
        while (scheduleId.endsWith("/")) scheduleId = scheduleId.substring(0, scheduleId.length() - 1);
        byte[] body = readBody(request);
        if (body == null) {
            GatfScheduleHandler.writeJson(response, HttpStatus.REQUEST_ENTITY_TOO_LARGE_413, GatfScheduleHandler.err("body larger than 1 MiB"));
            return;
        }
        Scheduler.WebhookResult r = schedules.scheduler().webhook(scheduleId, request::getHeader, body);
        if (r.run == null) {
            GatfScheduleHandler.writeJson(response, HttpStatus.UNAUTHORIZED_401, GatfScheduleHandler.err("signature check failed"));
            return;
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("runId", r.run.id);
        out.put("status", r.run.status);
        if (r.run.message != null) out.put("message", r.run.message);
        GatfScheduleHandler.writeJson(response, r.run.status == RunRecord.Status.SKIPPED ? HttpStatus.CONFLICT_409 : HttpStatus.ACCEPTED_202, out);
    }

    /** The raw body, or null when it exceeds {@link #MAX_BODY}. */
    static byte[] readBody(GatfRequest request) throws java.io.IOException {
        if (request.getContentLengthLong() > MAX_BODY) return null;
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        try (InputStream in = request.getInputStream()) {
            int n;
            while ((n = in.read(buf)) > 0) {
                if (b.size() + n > MAX_BODY) return null;
                b.write(buf, 0, n);
            }
        }
        return b.toByteArray();
    }
}
