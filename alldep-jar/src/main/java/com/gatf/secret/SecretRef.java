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

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Δ174: one {@code ${secret:...}} reference.
 * <ul>
 * <li>{@code ${secret:NAME}} and {@code ${secret:env:NAME}}: the environment variable {@code NAME};</li>
 * <li>{@code ${secret:file:PATH}}: the file's content, trailing newlines trimmed (relative paths resolve against the
 * test-cases base path);</li>
 * <li>{@code ${secret:vault:MOUNT/PATH#KEY}}: field {@code KEY} of the HashiCorp Vault KV v2 secret {@code PATH} on
 * mount {@code MOUNT} ({@code VAULT_ADDR}, plus {@code VAULT_TOKEN} or {@code VAULT_ROLE_ID}/{@code VAULT_SECRET_ID}).</li>
 * </ul>
 */
public final class SecretRef {

    public enum Source { ENV, FILE, VAULT }

    /** The whole token; group 1 is the body after {@code secret:}. {@code \\${secret:...}} is Velocity's escape: left alone. */
    public static final Pattern TOKEN = Pattern.compile("(?<!\\\\)\\$\\{secret:([^}\\s]+)\\}");
    private static final Pattern ENV_NAME = Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");

    public final Source source;
    /** env var name, file path, or {@code MOUNT/PATH} for Vault. */
    public final String locator;
    /** Vault field; null otherwise. */
    public final String key;
    /** The body as written ({@code vault:kv/app#pw}), the cache key. */
    public final String body;

    private SecretRef(Source source, String locator, String key, String body) {
        this.source = source; this.locator = locator; this.key = key; this.body = body;
    }

    /** Parse a token body (the part after {@code secret:}); throws {@link SecretException} if malformed. */
    public static SecretRef parse(String body) {
        if (body == null || body.isEmpty()) throw new SecretException("Empty secret ref ${secret:}");
        if (body.startsWith("env:")) return env(body.substring(4), body);
        if (body.startsWith("file:")) {
            String p = body.substring(5);
            if (p.isEmpty()) throw new SecretException("Secret ref ${secret:" + body + "} has no file path");
            return new SecretRef(Source.FILE, p, null, body);
        }
        if (body.startsWith("vault:")) {
            String rest = body.substring(6);
            int h = rest.lastIndexOf('#');
            if (h <= 0 || h == rest.length() - 1) {
                throw new SecretException("Secret ref ${secret:" + body + "} must be vault:MOUNT/PATH#KEY");
            }
            String path = rest.substring(0, h);
            while (path.startsWith("/")) path = path.substring(1);
            if (path.indexOf('/') <= 0 || path.endsWith("/") || path.contains("..")) {
                throw new SecretException("Secret ref ${secret:" + body + "} must be vault:MOUNT/PATH#KEY");
            }
            return new SecretRef(Source.VAULT, path, rest.substring(h + 1), body);
        }
        return env(body, body);
    }

    private static SecretRef env(String name, String body) {
        if (!ENV_NAME.matcher(name).matches()) {
            throw new SecretException("Secret ref ${secret:" + body + "}: '" + name + "' is not an environment variable name");
        }
        return new SecretRef(Source.ENV, name, null, body);
    }

    /** True if {@code text} contains a token. Cheap pre-check. */
    public static boolean present(String text) {
        return text != null && text.indexOf("${secret:") >= 0;
    }

    /** Every distinct token body in {@code text}, in order. */
    public static List<String> bodies(String text) {
        Set<String> out = new LinkedHashSet<>();
        if (present(text)) {
            Matcher m = TOKEN.matcher(text);
            while (m.find()) out.add(m.group(1));
        }
        return new ArrayList<>(out);
    }

    /** Vault mount (first path segment). */
    public String mount() { return locator.substring(0, locator.indexOf('/')); }

    /** Vault path under the mount. */
    public String path() { return locator.substring(locator.indexOf('/') + 1); }

    @Override
    public String toString() { return "${secret:" + body + "}"; }
}
