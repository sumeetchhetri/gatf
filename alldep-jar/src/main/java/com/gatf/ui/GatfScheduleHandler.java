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

import java.util.LinkedHashMap;
import java.util.Map;

import javax.ws.rs.core.MediaType;

import org.glassfish.grizzly.http.Method;
import org.glassfish.grizzly.http.server.HttpHandler;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.grizzly.http.server.Response;
import org.glassfish.grizzly.http.util.HttpStatus;

import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.schedule.RunRecord;
import com.gatf.schedule.ScheduleService;

/**
 * Δ197: the console's view of schedules (login-protected like every console route).
 *
 *   GET  /schedules                         -> { enabled, file, error?, schedules:[{id, cron, timezone, nextFire, triggers, running, queued, lastRun, ...}] }
 *   GET  /schedules/history?limit=N&id=X    -> { runs:[RunRecord...] } newest first
 *   POST /schedules/run?id=X                -> 202 { run } (queued) | 409 { run } (skipped: overlap or disabled) | 404
 */
public class GatfScheduleHandler extends HttpHandler {

    private final GatfConfigToolMojoInt mojo;
    private final ScheduleService schedules;

    public GatfScheduleHandler(GatfConfigToolMojoInt mojo, ScheduleService schedules) {
        this.mojo = mojo;
        this.schedules = schedules;
    }

    @Override
    public void service(Request request, Response response) throws Exception {
        AcceptanceTestContext.checkAuthAndSetCors(mojo, request, response);
        if (response.getStatus() == 401) return;
        response.setHeader("Cache-Control", "no-cache, no-store");
        String sub = resource(request.getRequestURI());
        try {
            if (sub.isEmpty()) {
                if (!request.getMethod().equals(Method.GET)) {
                    writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("only GET is supported here"));
                    return;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("enabled", schedules.enabled());
                out.put("file", schedules.fileName());
                if (schedules.loadError() != null) out.put("error", schedules.loadError());
                out.put("schedules", schedules.enabled() ? schedules.scheduler().status() : java.util.Collections.emptyList());
                writeJson(response, HttpStatus.OK_200, out);
            } else if (sub.equals("history")) {
                if (!request.getMethod().equals(Method.GET)) {
                    writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("only GET is supported here"));
                    return;
                }
                int limit = 50;
                String l = request.getParameter("limit");
                if (l != null) {
                    try {
                        limit = Math.max(1, Math.min(500, Integer.parseInt(l)));
                    } catch (NumberFormatException e) {
                        writeJson(response, HttpStatus.BAD_REQUEST_400, err("limit must be a number"));
                        return;
                    }
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("runs", schedules.enabled() ? schedules.scheduler().history().list(request.getParameter("id"), limit)
                        : java.util.Collections.emptyList());
                writeJson(response, HttpStatus.OK_200, out);
            } else if (sub.equals("run")) {
                if (!request.getMethod().equals(Method.POST)) {
                    writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("use POST"));
                    return;
                }
                if (!schedules.enabled()) {
                    writeJson(response, HttpStatus.SERVICE_UNAVAILABLE_503, err("schedules are not enabled (no valid " + schedules.fileName() + ")"));
                    return;
                }
                String id = request.getParameter("id");
                RunRecord r = id == null ? null : schedules.scheduler().fire(id, RunRecord.Trigger.MANUAL, "Run now from the console");
                if (r == null) {
                    writeJson(response, HttpStatus.NOT_FOUND_404, err("no such schedule"));
                    return;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("run", r);
                writeJson(response, r.status == RunRecord.Status.SKIPPED ? HttpStatus.CONFLICT_409 : HttpStatus.ACCEPTED_202, out);
            } else {
                writeJson(response, HttpStatus.NOT_FOUND_404, err("unknown resource"));
            }
        } catch (Exception e) {
            GatfConfigToolUtil.handleErrorJson(e, response, HttpStatus.INTERNAL_SERVER_ERROR_500);
        }
    }

    static String resource(String uri) {
        String s = uri.startsWith("/schedules") ? uri.substring("/schedules".length()) : uri;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    static Map<String, Object> err(String m) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("error", m);
        return e;
    }

    static void writeJson(Response response, HttpStatus status, Object o) throws Exception {
        byte[] b = WorkflowContextHandler.OM.writeValueAsBytes(o);
        response.setStatus(status);
        response.setContentType(MediaType.APPLICATION_JSON + "; charset=utf-8");
        response.setContentLength(b.length);
        response.getOutputStream().write(b);
    }
}
