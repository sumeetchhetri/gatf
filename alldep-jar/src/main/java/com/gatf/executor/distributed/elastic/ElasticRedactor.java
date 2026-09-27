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
package com.gatf.executor.distributed.elastic;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArraySet;

/**
 * Δ196: masks this run's secrets (the shared secret, a keystore password) in every line the elastic launcher logs or
 * puts in an exception: CLI output, worker logs, error messages.
 *
 * Δ174b: {@link #redact} masks resolved {@code ${secret:…}} values through the global {@link com.gatf.secret.Redactor}
 * first; this run's own values stay in the local set on purpose (registering them globally would mask short or common
 * values JVM-wide).
 */
public final class ElasticRedactor {

    public static final String MASK = "****";

    private final Set<String> secrets = new CopyOnWriteArraySet<>();

    /** Register a value to mask (any non-empty value: a short secret is still a secret, even if masking it shreds text). */
    public void add(String secret) {
        if (secret != null && !secret.isEmpty()) {
            secrets.add(secret);
        }
    }

    public String redact(String s) {
        if (s == null) return s;
        String r = com.gatf.secret.Redactor.mask(s);   // Δ174b
        for (String sec : secrets) {
            r = r.replace(sec, MASK);
        }
        return r;
    }

    public String redact(List<String> argv) {
        return redact(String.join(" ", argv));
    }
}
