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
package com.gatf.imports;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import com.gatf.secret.SecretFixture;

import java.util.LinkedHashMap;
import java.util.Map;

/** Δ174b leak test, import seam: a resolved {@code ${secret:…}} value never reaches the import CLI's printed variables or echoed source text. */
class ImportSecretsSecretLeakTest {

    static final String V = "lk174b-import-Q7vX2mR9pZw4";

    @AfterEach
    void forget() {
        SecretFixture.clear();
    }

    @Test
    void resolvedValueNeverInRedactedTextOrPrintedVariables() {
        String v = SecretFixture.resolve("LK174B_IMPORT", V);
        // harmless names: only the global redactor knows this is a secret
        String echoed = ImportSecrets.redactText("curl -H 'X-Trace: " + v + "' https://api.example.com/items?page=" + v);
        assertFalse(SecretFixture.leaks(echoed, V), echoed);
        assertTrue(echoed.contains("***"), echoed);

        Map<String, Object> vars = new LinkedHashMap<String, Object>();
        vars.put("region", "eu-" + v);
        vars.put("count", 3);
        vars.put("apiKey", v);
        String printed = String.valueOf(ImportSecrets.masked(vars));
        assertFalse(SecretFixture.leaks(printed, V), printed);
        assertTrue(printed.contains("count=3"), printed);
    }
}
