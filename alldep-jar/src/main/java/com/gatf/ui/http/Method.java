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

import java.util.Locale;
import java.util.Objects;

/**
 * Δ220: an HTTP method, compared by name ({@code Method.POST.equals(request.getMethod())}). Replaces the Grizzly
 * {@code Method} the handlers used, with the same constants and the same {@code toString()}.
 */
public final class Method {

    public static final Method GET = new Method("GET");
    public static final Method POST = new Method("POST");
    public static final Method PUT = new Method("PUT");
    public static final Method DELETE = new Method("DELETE");
    public static final Method HEAD = new Method("HEAD");
    public static final Method OPTIONS = new Method("OPTIONS");
    public static final Method PATCH = new Method("PATCH");
    public static final Method TRACE = new Method("TRACE");
    public static final Method CONNECT = new Method("CONNECT");

    private final String name;

    private Method(String name) {
        this.name = name;
    }

    /** The constant for {@code name} (case-insensitive), or a new instance for an extension method. */
    public static Method valueOf(String name) {
        String n = Objects.requireNonNull(name, "method").trim().toUpperCase(Locale.ROOT);
        for (Method m : new Method[] {GET, POST, PUT, DELETE, HEAD, OPTIONS, PATCH, TRACE, CONNECT}) {
            if (m.name.equals(n)) return m;
        }
        return new Method(n);
    }

    public String getMethodString() {
        return name;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Method && ((Method) o).name.equals(name);
    }

    @Override
    public int hashCode() {
        return name.hashCode();
    }

    @Override
    public String toString() {
        return name;
    }
}
