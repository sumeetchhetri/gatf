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
package com.gatf.protocol.grpc;

import java.util.Locale;

/** Δ165: gRPC status code names and numbers (the wire values, fixed by the gRPC spec). Pure, no gRPC types. */
public final class GrpcStatusNames {

    private static final String[] NAMES = {
        "OK", "CANCELLED", "UNKNOWN", "INVALID_ARGUMENT", "DEADLINE_EXCEEDED", "NOT_FOUND", "ALREADY_EXISTS",
        "PERMISSION_DENIED", "RESOURCE_EXHAUSTED", "FAILED_PRECONDITION", "ABORTED", "OUT_OF_RANGE", "UNIMPLEMENTED",
        "INTERNAL", "UNAVAILABLE", "DATA_LOSS", "UNAUTHENTICATED"
    };

    private GrpcStatusNames() {}

    /** The code for a name ({@code not_found}, {@code NOT_FOUND}) or number ({@code 5}); -1 when it is neither. Blank means OK. */
    public static int code(String s) {
        if (s == null || s.trim().isEmpty()) return 0;
        String t = s.trim();
        if (t.matches("\\d{1,2}")) {
            int n = Integer.parseInt(t);
            return n < NAMES.length ? n : -1;
        }
        String u = t.toUpperCase(Locale.ROOT);
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(u)) return i;
        return -1;
    }

    /** The name for a code, or {@code CODE_<n>} for a value outside the spec. */
    public static String name(int code) {
        return code >= 0 && code < NAMES.length ? NAMES[code] : "CODE_" + code;
    }
}
