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
package com.gatf.secret;

import static org.assertj.core.api.Assertions.assertThat;

import com.gatf.executor.validator.LogicalValidations;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Δ231: a logical-validation failure never prints a resolved secret, in the values or in the expression. */
class LogicalValidationsRedactionTest {

    static final String SECRET = "lv231-S3cr3t-Token-Value-0123456789-abcdefghijklmnopqrstuvwxyz";

    @AfterEach
    void forget() {
        Redactor.clear();
    }

    @Test
    void aSecretValueIsMasked() {
        Redactor.register(SECRET);
        String m = LogicalValidations.failureMessage("$apiKey == \"other\"", Map.of("apiKey", SECRET));
        assertThat(m).startsWith("Logical Validation failed for ($apiKey == \"other\") with $apiKey = \"")
                .contains(Redactor.MASK).doesNotContain(SECRET).doesNotContain(SECRET.substring(0, Redactor.SLICE));
    }

    @Test
    void aSecretCutByTheLengthLimitIsStillMasked() {
        Redactor.register(SECRET);
        String v = "y".repeat(100) + SECRET;   // the secret straddles the cut
        String m = LogicalValidations.failureMessage("$v == 1", Map.of("v", v));
        assertThat(m).doesNotContain(SECRET.substring(0, Redactor.SLICE)).doesNotContain(SECRET.substring(0, 8));
    }

    @Test
    void aSecretInTheExpressionIsMasked() {
        Redactor.register(SECRET);
        String m = LogicalValidations.failureMessage("$k == \"" + SECRET + "\"", Map.of("k", "x"));
        assertThat(m).doesNotContain(SECRET).contains("$k = \"x\"");
    }
}
