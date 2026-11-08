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

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.JavascriptExecutor;
import org.openqa.selenium.WebDriver;

/** Δ238: getAndroidDriver / getIOSDriver read the session's current driver (they tested the driver list, so were always null). */
class CurrentDriverAsTest {

    private static WebDriver driver(Class<?>... types) {
        Class<?>[] all = new Class<?>[types.length + 1];
        all[0] = WebDriver.class;
        System.arraycopy(types, 0, all, 1, types.length);
        return (WebDriver) Proxy.newProxyInstance(CurrentDriverAsTest.class.getClassLoader(), all, (p, m, a) -> null);
    }

    @Test
    void returnsTheCurrentDriverWhenItIsOfTheType() {
        WebDriver plain = driver(), js = driver(JavascriptExecutor.class);
        List<WebDriver> ds = new ArrayList<>(List.of(plain, js));
        assertSame(js, SeleniumTest.currentDriverAs(ds, 1, JavascriptExecutor.class));
        assertNull(SeleniumTest.currentDriverAs(ds, 0, JavascriptExecutor.class));
        assertSame(plain, SeleniumTest.currentDriverAs(ds, 0, WebDriver.class));
    }

    @Test
    void noDriverAtThatPositionIsNull() {
        List<WebDriver> ds = new ArrayList<>(List.of(driver()));
        assertNull(SeleniumTest.currentDriverAs(ds, 1, WebDriver.class));
        assertNull(SeleniumTest.currentDriverAs(ds, -1, WebDriver.class));
        assertNull(SeleniumTest.currentDriverAs(new ArrayList<>(), 0, WebDriver.class));
        assertNull(SeleniumTest.currentDriverAs(null, 0, WebDriver.class));
    }

    @Test
    void appiumDriversAreTheTypesTheGettersAskFor() {
        // the getters pass these classes; a plain WebDriver is neither
        WebDriver d = driver();
        List<WebDriver> ds = new ArrayList<>(List.of(d));
        assertNull(SeleniumTest.currentDriverAs(ds, 0, io.appium.java_client.android.AndroidDriver.class));
        assertNull(SeleniumTest.currentDriverAs(ds, 0, io.appium.java_client.ios.IOSDriver.class));
    }
}
