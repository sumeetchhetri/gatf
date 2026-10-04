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
package com.gatf.docsteps;

import java.net.URI;
import java.net.URISyntaxException;
import java.util.Arrays;
import java.util.Locale;

/**
 * Δ194: a mail server address, {@code scheme://host[:port]} with scheme smtp, smtps, imap, imaps, pop3 or pop3s.
 * Credentials never go in the address (they come from {@code user} and a {@code password} secret ref). Pure.
 */
public final class MailServer {

    public final String scheme;
    public final String host;
    public final int port;

    private MailServer(String scheme, String host, int port) {
        this.scheme = scheme;
        this.host = host;
        this.port = port;
    }

    /** True for smtps, imaps and pop3s (TLS from the first byte). */
    public boolean ssl() {
        return scheme.endsWith("s") && !"smtp".equals(scheme);
    }

    /** The jakarta.mail store / transport protocol name. */
    public String protocol() {
        return scheme;
    }

    public static int defaultPort(String scheme) {
        switch (scheme) {
        case "smtp": return 25;
        case "smtps": return 465;
        case "imap": return 143;
        case "imaps": return 993;
        case "pop3": return 110;
        default: return 995;
        }
    }

    /** Parse {@code v}; {@code schemes} are the ones allowed here. Throws IllegalArgumentException with the reason. */
    public static MailServer parse(String v, String... schemes) {
        String s = v == null ? "" : v.trim();
        String shown = s.replaceAll("//[^/?#]*@", "//***@");   // never echo credentials written into the address
        URI u;
        try {
            u = new URI(s);
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("server must be " + String.join("|", schemes) + "://HOST[:PORT] (" + shown + ")");
        }
        String sc = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
        if (!Arrays.asList(schemes).contains(sc) || u.getHost() == null || u.isOpaque()) {
            throw new IllegalArgumentException("server must be " + String.join("|", schemes) + "://HOST[:PORT] (" + shown + ")");
        }
        if (u.getRawUserInfo() != null) {
            throw new IllegalArgumentException("server must not hold credentials: use 'user' and 'password ${secret:...}'");
        }
        if ((u.getRawPath() != null && !u.getRawPath().isEmpty() && !"/".equals(u.getRawPath())) || u.getRawQuery() != null || u.getRawFragment() != null) {
            throw new IllegalArgumentException("server is scheme://HOST[:PORT] only (use 'folder' for the mailbox)");
        }
        int port = u.getPort() < 0 ? defaultPort(sc) : u.getPort();
        if (port < 1 || port > 65535) throw new IllegalArgumentException("server port must be 1..65535");
        return new MailServer(sc, u.getHost(), port);
    }

    @Override
    public String toString() {
        return scheme + "://" + host + ":" + port;
    }
}
