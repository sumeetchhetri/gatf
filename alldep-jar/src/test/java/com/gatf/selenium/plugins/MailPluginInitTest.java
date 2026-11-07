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
package com.gatf.selenium.plugins;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.simplejavamail.config.ConfigLoader;
import org.simplejavamail.config.ConfigLoader.Property;

import com.gatf.executor.core.AcceptanceTestContext;

/** Δ238: {@code mail.properties} still loads after simple-java-mail 8.12 dropped {@code loadProperties(File, boolean)}. */
class MailPluginInitTest {

    @AfterEach
    void reset() {
        ConfigLoader.loadProperties(new Properties(), false);
    }

    private static AcceptanceTestContext contextWith(File mailProperties) {
        return new AcceptanceTestContext() {
            @Override
            public File getResourceFile(String filename) {
                assertEquals("mail.properties", filename);
                return mailProperties;
            }
        };
    }

    @Test
    void initLoadsTheProjectMailProperties(@TempDir Path tmp) throws Exception {
        Path p = tmp.resolve("mail.properties");
        Files.write(p, "simplejavamail.smtp.host=smtp.example.test\nsimplejavamail.smtp.port=2525\n"
            .getBytes(StandardCharsets.UTF_8));
        MailPlugin.init(contextWith(p.toFile()));
        assertEquals("smtp.example.test", ConfigLoader.getStringProperty(Property.SMTP_HOST));
        assertEquals(Integer.valueOf(2525), ConfigLoader.getIntegerProperty(Property.SMTP_PORT));
    }

    @Test
    void aMissingFileIsIgnoredAsBefore(@TempDir Path tmp) {
        assertDoesNotThrow(() -> MailPlugin.init(contextWith(tmp.resolve("absent.properties").toFile())));
        assertFalse(ConfigLoader.hasProperty(Property.SMTP_HOST));
    }
}
