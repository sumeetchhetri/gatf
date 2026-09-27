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
package com.gatf.schedule;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Δ197: local masking helper. TODO(Δ174): the orchestrator rewires {@link #register} and {@link #mask} to Δ174's global
 * redactor ({@code com.gatf.secret.Redactor}) at merge; keep this API tiny so that is a two-line change.
 * Besides registered secrets it also strips credentials from URLs ({@code https://user:token@host} → {@code https://***@host}).
 */
public final class ScheduleRedactor {

    private static final Set<String> SECRETS = ConcurrentHashMap.newKeySet();
    private static final Pattern URL_USERINFO = Pattern.compile("(?i)\\b([a-z][a-z0-9+.-]*://)[^/\\s]+@");
    public static final String MASK = "***";

    private ScheduleRedactor() {}

    public static void register(String secret) {
        if (secret != null && secret.length() >= 4) SECRETS.add(secret);
    }

    public static String mask(String text) {
        if (text == null) return null;
        String t = text;
        for (String s : SECRETS) {
            if (t.contains(s)) t = t.replace(s, MASK);
        }
        return com.gatf.secret.Redactor.mask(URL_USERINFO.matcher(t).replaceAll("$1" + MASK + "@"));   // Δ174 (rewired at merge)
    }
}
