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

/**
 * Δ220: the status codes the GATF handlers answer with, named as Grizzly's {@code HttpStatus} named them, so the
 * handlers kept their {@code response.setStatus(HttpStatus.OK_200)} lines.
 */
public final class HttpStatus {

    public static final HttpStatus OK_200 = new HttpStatus(200, "OK");
    public static final HttpStatus CREATED_201 = new HttpStatus(201, "Created");
    public static final HttpStatus ACCEPTED_202 = new HttpStatus(202, "Accepted");
    public static final HttpStatus NO_CONTENT_204 = new HttpStatus(204, "No Content");
    public static final HttpStatus FOUND_302 = new HttpStatus(302, "Found");
    public static final HttpStatus NOT_MODIFIED_304 = new HttpStatus(304, "Not Modified");
    public static final HttpStatus BAD_REQUEST_400 = new HttpStatus(400, "Bad Request");
    public static final HttpStatus UNAUTHORIZED_401 = new HttpStatus(401, "Unauthorized");
    public static final HttpStatus FORBIDDEN_403 = new HttpStatus(403, "Forbidden");
    public static final HttpStatus NOT_FOUND_404 = new HttpStatus(404, "Not Found");
    public static final HttpStatus METHOD_NOT_ALLOWED_405 = new HttpStatus(405, "Method Not Allowed");
    public static final HttpStatus CONFLICT_409 = new HttpStatus(409, "Conflict");
    public static final HttpStatus REQUEST_ENTITY_TOO_LARGE_413 = new HttpStatus(413, "Request Entity Too Large");
    public static final HttpStatus UNSUPPORTED_MEDIA_TYPE_415 = new HttpStatus(415, "Unsupported Media Type");
    public static final HttpStatus INTERNAL_SERVER_ERROR_500 = new HttpStatus(500, "Internal Server Error");
    public static final HttpStatus SERVICE_UNAVAILABLE_503 = new HttpStatus(503, "Service Unavailable");

    private static final HttpStatus[] ALL = {OK_200, CREATED_201, ACCEPTED_202, NO_CONTENT_204, FOUND_302, NOT_MODIFIED_304,
            BAD_REQUEST_400, UNAUTHORIZED_401, FORBIDDEN_403, NOT_FOUND_404, METHOD_NOT_ALLOWED_405, CONFLICT_409,
            REQUEST_ENTITY_TOO_LARGE_413, UNSUPPORTED_MEDIA_TYPE_415, INTERNAL_SERVER_ERROR_500, SERVICE_UNAVAILABLE_503};

    private final int code;
    private final String reason;

    private HttpStatus(int code, String reason) {
        this.code = code;
        this.reason = reason;
    }

    /** The named constant for {@code code}, or an unnamed status. */
    public static HttpStatus getHttpStatus(int code) {
        for (HttpStatus s : ALL) {
            if (s.code == code) return s;
        }
        return new HttpStatus(code, "");
    }

    public int getStatusCode() {
        return code;
    }

    public String getReasonPhrase() {
        return reason;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof HttpStatus && ((HttpStatus) o).code == code;
    }

    @Override
    public int hashCode() {
        return code;
    }

    @Override
    public String toString() {
        return code + " " + reason;
    }
}
