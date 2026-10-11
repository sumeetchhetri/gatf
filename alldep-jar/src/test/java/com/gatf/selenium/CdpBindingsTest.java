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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ServiceLoader;

import org.junit.jupiter.api.Test;
import org.openqa.selenium.devtools.CdpInfo;
import org.openqa.selenium.devtools.CdpVersionFinder;
import org.openqa.selenium.devtools.idealized.Domains;

/** Δ211: the CDP bindings on the classpath serve Chrome 150-162, and the older ones work with this Selenium. */
class CdpBindingsTest {

    @Test
    void everyChromeFrom150To162HasACdpBinding() {
        CdpVersionFinder f = new CdpVersionFinder();
        for (int v = 150; v <= 162; v++) {
            assertThat(f.match(v + ".0.8103.79")).as("Chrome " + v).isPresent();
        }
    }

    /**
     * Mixed release lines (v150 from 4.48, v153 from 4.51): every binding's domain classes implement every abstract
     * method this Selenium's idealized API declares, so nothing throws AbstractMethodError at run time.
     */
    @Test
    void everyBindingImplementsThisSeleniumsDomainApi() throws Exception {
        int n = 0;
        for (CdpInfo info : ServiceLoader.load(CdpInfo.class, CdpInfo.class.getClassLoader())) {
            int v = info.getMajorVersion();
            Class<?> domains = Class.forName("org.openqa.selenium.devtools.v" + v + ".v" + v + "Domains");
            assertConcrete(domains, Domains.class);
            for (String m : new String[] { "Network", "Target", "Log", "Events", "Javascript" }) {
                Class<?> impl = Class.forName("org.openqa.selenium.devtools.v" + v + ".v" + v + m);
                assertConcrete(impl, domains.getMethod(m.toLowerCase(java.util.Locale.ROOT)).getReturnType());
            }
            n++;
        }
        assertThat(n).isGreaterThanOrEqualTo(5);
    }

    private static void assertConcrete(Class<?> impl, Class<?> api) {
        java.util.Deque<Class<?>> todo = new java.util.ArrayDeque<>(java.util.List.of(impl, api));
        java.util.Set<Class<?>> seen = new java.util.HashSet<>();
        while (!todo.isEmpty()) {
            Class<?> t = todo.pop();
            if (t == null || t == Object.class || !seen.add(t)) continue;
            for (Method m : t.getDeclaredMethods()) {
                if (!Modifier.isAbstract(m.getModifiers())) continue;
                Method found = findConcrete(impl, m.getName(), m.getParameterTypes());
                assertThat(found).as(impl.getName() + " implements " + t.getSimpleName() + "." + m.getName()).isNotNull();
            }
            if (t.getSuperclass() != null) todo.push(t.getSuperclass());
            for (Class<?> i : t.getInterfaces()) todo.push(i);
        }
    }

    private static Method findConcrete(Class<?> c, String name, Class<?>[] params) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Method m = k.getDeclaredMethod(name, params);
                if (!Modifier.isAbstract(m.getModifiers())) return m;
            } catch (NoSuchMethodException e) {
                // look further up
            }
        }
        for (Class<?> i : allInterfaces(c)) {
            try {
                Method m = i.getDeclaredMethod(name, params);
                if (m.isDefault()) return m;
            } catch (NoSuchMethodException e) {
                // not here
            }
        }
        return null;
    }

    private static java.util.Set<Class<?>> allInterfaces(Class<?> c) {
        java.util.Set<Class<?>> out = new java.util.LinkedHashSet<>();
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Class<?> i : k.getInterfaces()) {
                out.add(i);
                out.addAll(allInterfaces(i));
            }
        }
        return out;
    }

    /**
     * Δ211a: the older bindings must not pull their own Selenium core in (selenium-json 4.48 next to 4.54 broke every
     * BiDi subscription). Every core class comes from a jar of the pom's selenium.version.
     */
    @Test
    void seleniumCoreIsOneVersion() throws Exception {
        String pom = new String(java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("../pom.xml")), java.nio.charset.StandardCharsets.UTF_8);
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("<selenium.version>([^<]+)</selenium.version>").matcher(pom);
        assertThat(m.find()).isTrue();
        String jar = "-" + m.group(1) + ".jar";
        for (Class<?> c : new Class<?>[] { org.openqa.selenium.json.Json.class, org.openqa.selenium.WebDriver.class,
                org.openqa.selenium.remote.RemoteWebDriver.class, org.openqa.selenium.remote.http.HttpClient.class,
                org.openqa.selenium.bidi.BiDi.class, org.openqa.selenium.chrome.ChromeDriver.class }) {
            String src = String.valueOf(c.getProtectionDomain().getCodeSource().getLocation());
            assertThat(src).as(c.getName()).endsWith(jar);
        }
    }
}
