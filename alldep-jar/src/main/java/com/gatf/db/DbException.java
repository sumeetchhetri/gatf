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
package com.gatf.db;

/**
 * Δ184: every database failure. It extends {@link AssertionError} on purpose: the existing data-source paths
 * (providers, hooks, {@code #sql}/{@code #dsq} steps) already fail a case or step on an {@code AssertionError},
 * and generic {@code catch (Exception)} blocks can't swallow it.
 *
 * <p>The message is masked through {@link DbMask} when built, and the driver's cause is <b>not</b> kept, because
 * driver exceptions can carry the URL with its password; its class and masked message are folded into this message.
 */
public class DbException extends AssertionError {

    private static final long serialVersionUID = 1L;

    public DbException(String message) {
        super(DbMask.mask(message));
    }

    public DbException(String message, Throwable cause) {
        super(DbMask.mask(message + (cause == null ? "" : ": " + describe(cause))));
    }

    /** Class name and message of the cause chain (max 4 deep), masked. */
    static String describe(Throwable t) {
        StringBuilder b = new StringBuilder();
        int depth = 0;
        for (Throwable c = t; c != null && depth < 4; c = c.getCause() == c ? null : c.getCause(), depth++) {
            if (depth > 0) b.append(" <- ");
            b.append(c.getClass().getSimpleName());
            if (c.getMessage() != null) b.append(": ").append(c.getMessage());
        }
        return DbMask.mask(b.toString());
    }
}
