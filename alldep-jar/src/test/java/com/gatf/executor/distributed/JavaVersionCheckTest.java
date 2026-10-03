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
package com.gatf.executor.distributed;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Δ187a: the node's coordinator-vs-node Java version check (it crashed on a bare "25" and compared as text). */
class JavaVersionCheckTest {

    @Test
    void bareFeatureVersionsDoNotCrash() {
        assertFalse(DistributedGatfListener.remoteJavaNewer("25", "25"));
        assertTrue(DistributedGatfListener.remoteJavaNewer("25", "21.0.4"));
        assertFalse(DistributedGatfListener.remoteJavaNewer("21.0.4", "25"));
    }

    @Test
    void comparesNumbersNotText() {
        assertFalse(DistributedGatfListener.remoteJavaNewer("9", "21"));   // "9" > "21" as text
        assertTrue(DistributedGatfListener.remoteJavaNewer("21.0.10", "21.0.9"));
        assertFalse(DistributedGatfListener.remoteJavaNewer("21.0.4", "21.0.4+7-LTS"));
    }

    @Test
    void legacyAndOddVersions() {
        assertFalse(DistributedGatfListener.remoteJavaNewer("1.8.0_402", "17"));
        assertTrue(DistributedGatfListener.remoteJavaNewer("17", "1.8.0_402"));
        assertFalse(DistributedGatfListener.remoteJavaNewer("26-ea", "26"));
        assertFalse(DistributedGatfListener.remoteJavaNewer(null, "21"));
        assertFalse(DistributedGatfListener.remoteJavaNewer("garbage", "21"));
    }
}
