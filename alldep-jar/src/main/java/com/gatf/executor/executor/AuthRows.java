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
package com.gatf.executor.executor;

import java.util.List;

/**
 * Δ240e: whether the {@code authDataProvider} rows can supply the auth case's credentials. A disabled provider's rows
 * are an empty list, so the auth case used to fail with {@code IndexOutOfBoundsException: Index 0 out of bounds}
 * (or, for a later simulation, {@code IllegalArgumentException: bound must be positive}). It now fails with Δ232's
 * {@code provider <name> is disabled}, and an enabled provider without rows says so.
 */
public final class AuthRows {

    private AuthRows() {
    }

    /**
     * The reason the auth case cannot take its credentials from provider {@code name}, or null when it can.
     *
     * @param disabledMessage the context's disabled-provider message for {@code name} (null when enabled)
     * @param rows            the provider's rows
     */
    public static String problem(String name, String disabledMessage, List<?> rows) {
        if (disabledMessage != null) return disabledMessage;
        if (rows == null || rows.isEmpty()) return "authDataProvider " + name + " has no rows";
        return null;
    }
}
