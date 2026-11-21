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
package com.gatf.selenium;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;

/** Δ233: where GATF_CHROME_BINARY / -Dgatf.chrome.binary applies. */
class LocalChromeBinaryTest {

    @Test
    void envWinsOverProperty() {
        assertEquals("/opt/a/chrome", LocalChromeBinary.configured(" /opt/a/chrome ", "/opt/b/chrome"));
        assertEquals("/opt/b/chrome", LocalChromeBinary.configured("  ", "/opt/b/chrome"));
        assertNull(LocalChromeBinary.configured(null, " "));
    }

    @Test
    void propertyIsForwardedToTheDebuggee() {
        Map<String, String> p = new HashMap<String, String>();
        assertEquals(Collections.emptyList(), LocalChromeBinary.jvmForwardArgs(p));
        p.put("gatf.chrome.binary", "  ");
        assertEquals(Collections.emptyList(), LocalChromeBinary.jvmForwardArgs(p));
        p.put("gatf.chrome.binary", " /opt/My Chrome/chrome ");
        // one argv entry (ProcessBuilder, no shell), so a space in the path is safe
        assertEquals(Collections.singletonList("-Dgatf.chrome.binary=/opt/My Chrome/chrome"), LocalChromeBinary.jvmForwardArgs(p));
        assertEquals(Collections.emptyList(), LocalChromeBinary.jvmForwardArgs(null));
    }

    @Test
    void recorderKeepsAVisibleBrowser() {
        assertEquals("/opt/c/chrome", LocalChromeBinary.recorderBinary("/opt/c/chrome"));
        assertNull(LocalChromeBinary.recorderBinary("headless-shell"));
        assertNull(LocalChromeBinary.recorderBinary(" Chrome-Headless-Shell "));
        assertNull(LocalChromeBinary.recorderBinary(null));
    }
}
