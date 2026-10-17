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

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.chrome.ChromeOptions;
import org.openqa.selenium.edge.EdgeOptions;

/** Δ212 m6: the retry removes only what GATF added. */
class SocketStripTest {

    @Test
    void stripsTheSocketAndOnlyTheInsecureCertsGatfAdded() {
        ChromeOptions c = new ChromeOptions();
        c.setCapability("webSocketUrl", true);
        c.setCapability("acceptInsecureCerts", true);
        BrowserDrivers.stripSocket(c, true);
        assertThat(c.getCapability("webSocketUrl")).isNull();
        assertThat(c.getCapability("acceptInsecureCerts")).isNull();
        assertThat(c.asMap()).doesNotContainKeys("webSocketUrl", "acceptInsecureCerts");

        EdgeOptions e = new EdgeOptions();
        e.setCapability("webSocketUrl", true);
        e.setCapability("acceptInsecureCerts", true);   // the user's (or codegen's) own
        BrowserDrivers.stripSocket(e, false);
        assertThat(e.getCapability("webSocketUrl")).isNull();
        assertThat(e.getCapability("acceptInsecureCerts")).isEqualTo(true);
    }
}
