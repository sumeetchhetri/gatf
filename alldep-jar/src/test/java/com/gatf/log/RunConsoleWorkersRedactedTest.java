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
package com.gatf.log;

import org.junit.jupiter.api.Test;

/**
 * Wave-4 merge: with a secret registered anywhere in the JVM (another test, or a real run's ${secret:}), the run console
 * wrote through Redactor's masking stream line by line, and a parallel println could split a result from its error
 * lines (RunConsoleWorkersTest failed on Sumeet's Mac, depending on test order). The same check, with a secret set.
 */
class RunConsoleWorkersRedactedTest {
    @Test
    void blocksStayWholeWhileSecretsAreMasked() throws Exception {
        com.gatf.secret.Redactor.register("rc-workers-s3cr3t-value");
        // Δ244e: run the borrowed test with its own @BeforeEach/@AfterEach. Without plain(), gatf.color stayed "auto",
        // and on GitHub Actions (GITHUB_ACTIONS set) every result line ended in an ANSI reset, so "(3ms)$" never matched.
        for (int i = 0; i < 3; i++) {
            RunConsoleWorkersTest t = new RunConsoleWorkersTest();
            t.plain();
            try {
                t.parallelWorkersNeverInterleaveABlock();
            } finally {
                t.reset();
            }
        }
    }
}
