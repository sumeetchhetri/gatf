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
package com.gatf.protocol.grpc;

import java.util.Locale;

/**
 * Δ165: where a call goes. Parsed from {@code grpc.target} or, when that is blank, from the case's {@code baseUrl}.
 * {@code grpcs://} and {@code https://} mean TLS; {@code grpc://}, {@code http://} and a bare {@code host:port} mean
 * plaintext unless the port is 443. {@code grpc.tls} overrides. Pure.
 */
public final class GrpcTarget {

    public final String host;
    public final int port;
    public final boolean tls;

    GrpcTarget(String host, int port, boolean tls) {
        this.host = host;
        this.port = port;
        this.tls = tls;
    }

    public static GrpcTarget parse(String target, String baseUrl, Boolean tlsOverride) {
        String t = target != null && !target.trim().isEmpty() ? target.trim() : baseUrl;
        if (t == null || t.trim().isEmpty()) {
            throw new IllegalArgumentException("no gRPC target: set grpc.target (host:port) or the case/config baseUrl");
        }
        t = t.trim();
        Boolean schemeTls = null;
        int sep = t.indexOf("://");
        if (sep > 0) {
            String scheme = t.substring(0, sep).toLowerCase(Locale.ROOT);
            switch (scheme) {
                case "grpcs": case "https": schemeTls = true; break;
                case "grpc": case "http": case "h2c": schemeTls = false; break;
                default: throw new IllegalArgumentException("unsupported gRPC target scheme '" + scheme + "' in " + t + " (use grpc://, grpcs://, http:// or https://)");
            }
            t = t.substring(sep + 3);
        }
        int slash = t.indexOf('/');
        if (slash >= 0) t = t.substring(0, slash);       // a baseUrl path is not part of the address
        int at = t.lastIndexOf('@');
        if (at >= 0) t = t.substring(at + 1);           // never send userinfo
        String host;
        int port = -1;
        if (t.startsWith("[")) {                        // [ipv6]:port
            int close = t.indexOf(']');
            if (close < 0) throw new IllegalArgumentException("bad IPv6 address in gRPC target: " + t);
            host = t.substring(1, close);
            String rest = t.substring(close + 1);
            if (rest.startsWith(":")) port = port(rest.substring(1), t);
        } else {
            int colon = t.lastIndexOf(':');
            if (colon >= 0 && t.indexOf(':') == colon) {
                host = t.substring(0, colon);
                port = port(t.substring(colon + 1), t);
            } else {
                host = t;
            }
        }
        if (host.isEmpty()) throw new IllegalArgumentException("no host in gRPC target: " + t);
        boolean tls;
        if (tlsOverride != null) tls = tlsOverride;
        else if (schemeTls != null) tls = schemeTls;
        else tls = port == 443;
        if (port < 0) port = tls ? 443 : (schemeTls == null ? -1 : 80);
        if (port < 0) throw new IllegalArgumentException("no port in gRPC target: " + t + " (host:port)");
        return new GrpcTarget(host, port, tls);
    }

    private static int port(String s, String whole) {
        try {
            int p = Integer.parseInt(s);
            if (p > 0 && p < 65536) return p;
        } catch (NumberFormatException e) {
            // fall through
        }
        throw new IllegalArgumentException("bad port in gRPC target: " + whole);
    }

    /** {@code host:port} as a gRPC target string (IPv6 bracketed). */
    public String authority() {
        return (host.indexOf(':') >= 0 ? "[" + host + "]" : host) + ":" + port;
    }

    @Override
    public String toString() {
        return (tls ? "grpcs://" : "grpc://") + authority();
    }
}
