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
package com.gatf.selenium.cdp;

/**
 * Δ214: a CDP command failed: the browser answered with an error ({@link #code()}), it did not answer in time
 * ({@link #timedOut()}), or the connection is closed ({@link #closed()}).
 *
 * @author Sumeet Chhetri
 */
public final class CdpException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** JSON-RPC "method not found": the browser no longer (or does not yet) have this CDP method. */
    public static final int METHOD_NOT_FOUND = -32601;
    /** Not a browser error code: no answer within the timeout. */
    public static final int TIMEOUT = -1;
    /** Not a browser error code: the connection closed before the answer. */
    public static final int CLOSED = -2;

    private final int code;
    private final String method;

    public CdpException(String method, int code, String message) {
        super(method + ": " + message + (code > TIMEOUT || code < CLOSED ? " (" + code + ")" : ""));
        this.method = method;
        this.code = code;
    }

    /** The browser's error code, or {@link #TIMEOUT} / {@link #CLOSED}. */
    public int code() { return code; }

    /** The CDP method that failed. */
    public String method() { return method; }

    public boolean timedOut() { return code == TIMEOUT; }

    public boolean closed() { return code == CLOSED; }

    /**
     * The browser does not know the method: code -32601, or the "'X' wasn't found" text some Chrome builds send with
     * the generic server-error code.
     */
    public boolean methodNotFound() {
        if (code == METHOD_NOT_FOUND) return true;
        String m = getMessage();
        return m != null && m.contains("wasn't found");
    }
}
