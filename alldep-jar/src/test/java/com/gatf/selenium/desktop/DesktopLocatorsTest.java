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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** Δ178 R1: seleasy locators → Appium strategies on a desktop session. */
public class DesktopLocatorsTest {

    @Test
    public void idIsTheAccessibilityIdAndNameIsAppiumsName() {
        for (DesktopPlatform p : DesktopPlatform.values()) {
            assertEquals("accessibility id=15", DesktopLocators.map(p, "id", "15").toString());
            assertEquals("accessibility id=15", DesktopLocators.map(p, "ID", "15").toString());
            assertEquals("name=Text Editor", DesktopLocators.map(p, "name", "Text Editor").toString());
            assertEquals("class name=Edit", DesktopLocators.map(p, "class", "Edit").toString());
            assertEquals("class name=Edit", DesktopLocators.map(p, "className", "Edit").toString());
            assertEquals("xpath=//Edit", DesktopLocators.map(p, "xpath", "//Edit").toString());
        }
        assertEquals("tag name=edit", DesktopLocators.map(DesktopPlatform.WINDOWS, "tag", "edit").toString());
        assertEquals("tag name=edit", DesktopLocators.map(DesktopPlatform.WINDOWS, "tagname", "edit").toString());
        DesktopLocators.Unsupported u = assertThrows(DesktopLocators.Unsupported.class, () -> DesktopLocators.map(DesktopPlatform.MAC2, "tag", "x"));
        assertTrue(u.getMessage().contains("use class@ with the element type"), u.getMessage());
    }

    @Test
    public void webLocatorsAreRefusedWithTheAlternatives() {
        for (String by : new String[] {"css", "cssselector", "text", "linkText", "partialLinkText", "jq", "jquery", "$", "role", "label",
                "placeholder", "testid", "alt", "title", "aid", "accessibilityid", "", null}) {
            DesktopLocators.Unsupported u = assertThrows(DesktopLocators.Unsupported.class, () -> DesktopLocators.map(DesktopPlatform.WINDOWS, by, "v"), by);
            assertTrue(u.getMessage().endsWith("is a web locator; appium-windows finds elements with id@ (accessibility id), name@, class@, tag@ or xpath@"), u.getMessage());
        }
        DesktopLocators.Unsupported m = assertThrows(DesktopLocators.Unsupported.class, () -> DesktopLocators.map(DesktopPlatform.MAC2, "css", "#a"));
        assertEquals("css@#a is a web locator; appium-mac2 finds elements with id@ (accessibility id), name@, class@ or xpath@", m.getMessage());
        assertEquals("near (relative locator) is web-only; appium-mac2 finds elements with id@ (accessibility id), name@, class@ or xpath@",
                DesktopLocators.relative(DesktopPlatform.MAC2, "near").getMessage());
    }
}
