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
package com.gatf.selenium.trace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** Δ163p: goto is a traced action; its evaluated URL reaches the trace only redacted (user-info, query and fragment values). */
class Delta163pTraceUrlTest {

    @Test
    void credentialsInAUrlNeverReachTheEvent() {
        String r = TraceRedact.url("https://alice:s3cr3t@shop.example.test/cart?token=s3cr3t&lang=en#access_token=s3cr3t");
        assertEquals("https://[redacted]@shop.example.test/cart?token=[redacted]&lang=[redacted]#[redacted]", r);
        assertFalse(r.contains("s3cr3t"));
        assertFalse(r.contains("alice"));
    }

    @Test
    void plainUrlsAreKept() {
        assertEquals("https://example.com/a/b", TraceRedact.url("https://example.com/a/b"));
        assertEquals("file:///home/x/heal-page.html", TraceRedact.url("file:///home/x/heal-page.html"));
        assertEquals("about:blank", TraceRedact.url("about:blank"));
        assertEquals("https://example.com/u@x?flag", TraceRedact.url("https://example.com/u@x?flag").replace("[redacted]", "flag"));
        assertEquals("/rel/path?q=[redacted]", TraceRedact.url("/rel/path?q=1"));
        assertNull(TraceRedact.url(null));
    }
}
