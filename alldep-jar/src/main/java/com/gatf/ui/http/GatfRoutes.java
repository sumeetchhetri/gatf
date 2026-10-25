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
package com.gatf.ui.http;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Δ220: the path-prefix routing table, as Grizzly's {@code addHttpHandler(handler, "/api")} mapped it: a handler
 * registered under {@code /api} answers {@code /api} and everything under {@code /api/}; the longest registered
 * prefix wins; {@code /} (or {@code ""}) is the fallback for every other path. Pure and thread-safe.
 */
public final class GatfRoutes {

    /** A matched route: the handler and the context path it was registered under ({@code ""} for the root). */
    public static final class Match {
        public final String contextPath;
        public final GatfHttpHandler handler;

        Match(String contextPath, GatfHttpHandler handler) {
            this.contextPath = contextPath;
            this.handler = handler;
        }
    }

    private final Map<String, GatfHttpHandler> byPath = new LinkedHashMap<String, GatfHttpHandler>();

    /** {@code "/api/"} and {@code "api"} are {@code "/api"}; {@code ""} and {@code "/"} are the root ({@code ""}). */
    public static String normalize(String path) {
        String p = path == null ? "" : path.trim();
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (!p.isEmpty() && !p.startsWith("/")) p = "/" + p;
        return p;
    }

    /** Registers {@code handler} under {@code path}, replacing what was there. */
    public synchronized void add(String path, GatfHttpHandler handler) {
        if (handler == null) throw new NullPointerException("handler");
        byPath.put(normalize(path), handler);
    }

    public synchronized GatfHttpHandler remove(String path) {
        return byPath.remove(normalize(path));
    }

    /** The registrations in order, keyed by normalized context path ({@code ""} = root). */
    public synchronized Map<String, GatfHttpHandler> snapshot() {
        return Collections.unmodifiableMap(new LinkedHashMap<String, GatfHttpHandler>(byPath));
    }

    /** The handler for a decoded request path, or null when nothing (not even a root handler) is registered for it. */
    public synchronized Match match(String decodedPath) {
        String path = decodedPath == null || decodedPath.isEmpty() ? "/" : decodedPath;
        String best = null;
        for (String p : byPath.keySet()) {
            if (p.isEmpty()) continue;
            if ((path.equals(p) || path.startsWith(p + "/")) && (best == null || p.length() > best.length())) best = p;
        }
        if (best != null) return new Match(best, byPath.get(best));
        GatfHttpHandler root = byPath.get("");
        return root == null ? null : new Match("", root);
    }
}
