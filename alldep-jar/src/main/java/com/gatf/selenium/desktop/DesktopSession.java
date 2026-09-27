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
package com.gatf.selenium.desktop;

import java.util.function.Supplier;

/**
 * Δ178: a driver that drives a desktop app (open appium-windows / appium-mac2). The runtime asks this, not
 * {@code platformName}, to decide that a session is a desktop session.
 */
public interface DesktopSession {

    DesktopPlatform desktopPlatform();

    /** The current seleasy {@code file:line} for step errors (empty when unbound). */
    String where();

    /** Binds the script's current-line supplier (SeleniumTest#__mwhere__). */
    void bindWhere(Supplier<String> where);
}
