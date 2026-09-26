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

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import java.util.function.Function;

/**
 * Δ197: resolves a secret reference ({@code env:NAME} or {@code file:/path}) to its value. A schedules file never holds
 * a secret itself. Every resolved value is registered with {@link ScheduleRedactor} so it can never reach history, logs or
 * an HTTP reply. TODO(Δ174): once Δ174 merges, delegate to its {@code com.gatf.secret} reference syntax.
 */
public final class SecretRef {

    private SecretRef() {}

    public static boolean isReference(String ref) {
        if (ref == null) return false;
        if (ref.startsWith("env:")) return ref.length() > 4 && ref.substring(4).matches("[A-Za-z_][A-Za-z0-9_]*");
        if (ref.startsWith("file:")) return ref.length() > 5;
        return false;
    }

    /** Resolves against the process environment; relative files are read from {@code root}. */
    public static String resolve(String ref, File root) throws IOException {
        return resolve(ref, root, System.getenv()::get);
    }

    static String resolve(String ref, File root, Function<String, String> env) throws IOException {
        if (!isReference(ref)) throw new IOException("not a secret reference (use env:NAME or file:/path)");
        String v;
        if (ref.startsWith("env:")) {
            v = env.apply(ref.substring(4));
            if (v == null) throw new IOException("environment variable " + ref.substring(4) + " is not set");
        } else {
            File f = new File(ref.substring(5));
            if (!f.isAbsolute()) f = new File(root, ref.substring(5));
            v = new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
        }
        v = v.trim();
        if (v.length() < 16) throw new IOException("secret from " + ref + " is shorter than 16 characters");
        ScheduleRedactor.register(v);
        return v;
    }

    static String resolve(String ref, File root, Map<String, String> env) throws IOException {
        return resolve(ref, root, env::get);
    }
}
