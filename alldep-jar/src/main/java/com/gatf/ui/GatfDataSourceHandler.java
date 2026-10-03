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
import java.util.List;
import java.util.Map;

import javax.ws.rs.core.MediaType;

import org.glassfish.grizzly.http.Method;
import org.glassfish.grizzly.http.server.HttpHandler;
import org.glassfish.grizzly.http.server.Request;
import org.glassfish.grizzly.http.server.Response;
import org.glassfish.grizzly.http.util.HttpStatus;

import com.gatf.db.console.DataSourceConsole;
import com.gatf.executor.core.AcceptanceTestContext;
import com.gatf.executor.core.GatfExecutorConfig;
import com.gatf.executor.core.WorkflowContextHandler;
import com.gatf.executor.dataprovider.GatfTestDataSource;
import com.gatf.executor.env.EnvProfiles;

/**
 * Δ201: the SPA's data-source panel (login-protected and behind {@code UiGuard} like every console route).
 *
 *   GET  /datasources[?config=f]         -> { profile, protected, dataSources:[{name, kind, url (masked), user, hasPassword, allowWrites, poolSize}] }
 *   POST /datasources/test   {name}       -> { ok, message, durationMs }   (never the password)
 *   POST /datasources/query  {name, query, collection?, maxRows?, timeoutSec?}
 *                                         -> { columns, rows, truncated, durationMs } | 400 { error, refused } for a non-SELECT
 */
public class GatfDataSourceHandler extends HttpHandler {

    static final int MAX_BODY = 64 * 1024;

    private final GatfConfigToolMojoInt mojo;

    public GatfDataSourceHandler(GatfConfigToolMojoInt mojo) {
        this.mojo = mojo;
    }

    @Override
    public void service(Request request, Response response) throws Exception {
        AcceptanceTestContext.checkAuthAndSetCors(mojo, request, response);
        if (response.getStatus() == 401) return;
        response.setHeader("Cache-Control", "no-cache, no-store");
        String sub = resource(request.getRequestURI());
        try {
            GatfExecutorConfig cfg = GatfConfigToolUtil.getGatfExecutorConfig(mojo, null, request.getParameter("config"));
            List<GatfTestDataSource> all = cfg == null || cfg.getGatfTestDataConfig() == null ? null
                    : cfg.getGatfTestDataConfig().getDataSourceList();
            if (sub.isEmpty()) {
                if (!request.getMethod().equals(Method.GET)) {
                    writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("only GET is supported here"));
                    return;
                }
                Map<String, Object> out = new LinkedHashMap<>();
                out.put("profile", EnvProfiles.active());
                out.put("protected", EnvProfiles.activeProtected());
                out.put("dataSources", DataSourceConsole.list(all));
                writeJson(response, HttpStatus.OK_200, out);
                return;
            }
            if (!sub.equals("test") && !sub.equals("query")) {
                writeJson(response, HttpStatus.NOT_FOUND_404, err("unknown resource"));
                return;
            }
            if (!request.getMethod().equals(Method.POST)) {
                writeJson(response, HttpStatus.METHOD_NOT_ALLOWED_405, err("use POST"));
                return;
            }
            Map<String, Object> body = readBody(request.getInputStream());
            if (body == null) {
                writeJson(response, HttpStatus.BAD_REQUEST_400, err("expected a JSON object of at most " + MAX_BODY + " bytes"));
                return;
            }
            GatfTestDataSource ds = DataSourceConsole.find(all, str(body.get("name")));
            if (ds == null) {
                writeJson(response, HttpStatus.NOT_FOUND_404, err("no data source named " + str(body.get("name"))));
                return;
            }
            ClassLoader cl = mojo.getContext() != null ? mojo.getContext().getProjectClassLoader() : null;
            DataSourceConsole.Opener opener = DataSourceConsole.opener(cl);
            if (sub.equals("test")) {
                writeJson(response, HttpStatus.OK_200, DataSourceConsole.test(ds, opener, DataSourceConsole.DEFAULT_TIMEOUT_SEC));
            } else {
                Map<String, Object> r = DataSourceConsole.query(ds, opener, str(body.get("query")), str(body.get("collection")),
                        num(body.get("maxRows")), num(body.get("timeoutSec")));
                writeJson(response, Boolean.TRUE.equals(r.get("refused")) ? HttpStatus.BAD_REQUEST_400 : HttpStatus.OK_200, r);
            }
        } catch (Exception e) {
            GatfConfigToolUtil.handleErrorJson(e, response, HttpStatus.INTERNAL_SERVER_ERROR_500);
        }
    }

    static String resource(String uri) {
        String s = uri.startsWith("/datasources") ? uri.substring("/datasources".length()) : uri;
        int q = s.indexOf('?');
        if (q >= 0) s = s.substring(0, q);
        while (s.startsWith("/")) s = s.substring(1);
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        return s;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> readBody(InputStream in) throws Exception {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            b.write(buf, 0, n);
            if (b.size() > MAX_BODY) return null;
        }
        try {
            Object o = WorkflowContextHandler.OM.readValue(b.toByteArray(), Object.class);
            return o instanceof Map ? (Map<String, Object>) o : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Integer num(Object o) {
        if (o instanceof Number) return ((Number) o).intValue();
        if (o instanceof String) {
            try {
                return Integer.parseInt(((String) o).trim());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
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
