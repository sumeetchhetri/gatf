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

import java.util.HashMap;
import java.util.Map;

/**
 * Δ174b: test support for the per-seam leak tests outside {@code com.gatf.secret}. A test resolves a real
 * {@code ${secret:NAME}} ref (from a fake environment, so it goes through {@link Secrets#resolve} and is registered
 * with the global {@link Redactor} exactly as in a run), then checks a seam's output; {@link #clear} forgets every
 * value afterwards so no other test sees a registered secret. Values must be unique and 12+ characters.
 */
public final class SecretFixture {

    private static final Map<String, String> ENV = new HashMap<>();

    private SecretFixture() {}

    /** Puts {@code value} in the fake environment as {@code name} and returns {@code ${secret:name}} resolved. */
    public static String resolve(String name, String value) {
        ENV.put(name, value);
        Secrets.reset(ENV::get, null);
        return Secrets.expand("${secret:" + name + "}");
    }

    /** Puts {@code value} in the fake environment only (the code under test resolves the ref itself). */
    public static void env(String name, String value) {
        ENV.put(name, value);
        Secrets.reset(ENV::get, null);
    }

    /** Forgets every registered value and the fake environment. */
    public static void clear() {
        ENV.clear();
        Redactor.clear();
        Secrets.reset(null, null);
    }

    /** True if {@code text} holds {@code value} or any {@link Redactor#SLICE}-character slice of it. */
    public static boolean leaks(String text, String value) {
        if (text == null) return false;
        if (text.contains(value)) return true;
        for (int i = 0; i + Redactor.SLICE <= value.length(); i++) {
            if (text.contains(value.substring(i, i + Redactor.SLICE))) return true;
        }
        return false;
    }
}
