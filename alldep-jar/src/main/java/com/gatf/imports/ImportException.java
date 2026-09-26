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
package com.gatf.imports;

/**
 * Δ189: the one exception an importer throws for input it cannot read ("not a HAR file", a JSON or XML syntax error,
 * nothing importable). It extends {@link IllegalArgumentException} so the existing callers (the /import endpoint and
 * {@code gatf import}) keep reporting it as a user error. {@link Importers#importSource} turns any other runtime
 * exception escaping an importer into one, flagged {@link #internal}; the fuzz test fails on those.
 */
public class ImportException extends IllegalArgumentException {

    private static final long serialVersionUID = 1L;

    /** Where in the source, when known ("line 3, column 7", "entries[2]"); null otherwise. */
    public final String location;
    /** True when this wraps an unexpected runtime exception of an importer (a bug), not a rejected input. */
    public final boolean internal;

    public ImportException(String message) {
        this(message, null, null, false);
    }

    public ImportException(String message, String location) {
        this(message, location, null, false);
    }

    public ImportException(String message, String location, Throwable cause, boolean internal) {
        super(location == null ? message : message + " (at " + location + ")", cause);
        this.location = location;
        this.internal = internal;
    }
}
