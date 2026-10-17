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

/**
 * Δ212: the browser features {@code SeleniumTest.initBrowser} and the upload step used to drive over raw CDP. They are
 * session features, not trace capabilities, so they are not listed in a trace's {@code metadata.json}. Each one is
 * served through {@link BrowserControl} by CDP, by WebDriver BiDi, or (hybrid) by whichever side {@link HybridTransport}
 * picks; see {@link ParityMatrix}.
 */
public enum SessionFeature {
    CONSOLE_LOG,        // `logconsole`: CDP Log.entryAdded / BiDi log.entryAdded
    NETWORK_LOG,        // `lognw`: CDP Network.requestWillBeSent + responseReceived / BiDi network.beforeRequestSent + responseCompleted
    TAB_TRACKING,       // CDP Target.targetCreated/Destroyed / BiDi browsingContext.contextCreated/Destroyed
    CACHE_DISABLED,     // CDP Network.setCacheDisabled / BiDi network.setCacheBehavior bypass
    INSECURE_CERTS,     // CDP Security.setIgnoreCertificateErrors / the acceptInsecureCerts capability
    RESPONSE_CAPTURE,   // netapix: CDP Fetch (response stage) / BiDi network data collector + responseCompleted + getData
    FILE_UPLOAD         // `upload`: CDP DOM.querySelector + setFileInputFiles / BiDi input.setFiles
}
