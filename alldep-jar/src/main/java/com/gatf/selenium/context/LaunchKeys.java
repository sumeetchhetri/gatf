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
package com.gatf.selenium.context;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Δ240g: one script's {@link WorkerPool} keys, taken from the options the script asked for, before its browser is
 * launched. Selenium's driver finder writes what it resolved into the options it was given while it launches (a local
 * ChromeDriver / EdgeDriver / FirefoxDriver sets {@code binary} to the browser Selenium Manager found and drops
 * {@code browserVersion}), so a key taken after the launch never matched the next script's key taken before it: every
 * script under {@code browserContexts: worker} replaced the worker's browser ("this script asks for another browser
 * or other options"). The key a script adopts its new browser under is the key it looked the pool up with. Pure.
 */
public final class LaunchKeys implements java.io.Serializable {

    private static final long serialVersionUID = 1L;
    private final Map<String, String> keys = new ConcurrentHashMap<String, String>();

    /** Before the launch ({@link WorkerPool#acquire}): compute and remember the key of browser {@code bkey}. */
    public String before(String bkey, Supplier<String> compute) {
        String k = compute.get();
        if (bkey != null && k != null) keys.put(bkey, k);
        return k;
    }

    /**
     * After the launch ({@link WorkerPool#adopt}): the key {@link #before} took for {@code bkey}, used once; computed
     * now only when no lookup preceded the launch.
     */
    public String after(String bkey, Supplier<String> compute) {
        String k = bkey == null ? null : keys.remove(bkey);
        return k != null ? k : compute.get();
    }
}
