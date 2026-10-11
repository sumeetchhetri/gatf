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

import org.junit.jupiter.api.Test;

/**
 * Δ182 pin, results family (FailCommand, PassCommand, WarnCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182ResultsPinTest {

    static String dump(Command c) {
        StringBuilder b = new StringBuilder(c.getClass().getSimpleName()).append('{').append(c.toCmd()).append(" => ").append(c.javacode()).append('}');
        if (c.children != null && !c.children.isEmpty()) {
            b.append('[');
            for (Command k : c.children) b.append(dump(k)).append(';');
            b.append(']');
        }
        return b.toString();
    }

    static String norm(String s) {
        return s == null ? null : s.replaceAll("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}", "<uuid>")
                .replaceAll("[0-9]{10,}\\.png", "<n>.png");
    }

    static String run(String line) {
        Command.CommandState st = new Command.CommandState();
        try {
            Command c = Command.parse(new Object[] { line, 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
            return c == null ? "NULL" : norm(dump(c));
        } catch (Throwable t) {
            // a NullPointerException is pinned by type only: its helpful-NPE text depends on JVM flags
            return t instanceof NullPointerException ? "ERR:NullPointerException" : "ERR:" + t.getClass().getSimpleName() + ":" + norm(String.valueOf(t.getMessage()));
        }
    }

    static final String[][] ROWS = {
        { "FailCommand", "fail", "FailCommand{fail \"Test/Subtest Failed\" => if(true)\n{\nthrow new FailSubTestException(\"Test/Subtest Failed\");\n}}" },
        { "FailCommand", "fail \"Test failed\"", "FailCommand{fail \"Test failed\" => if(true)\n{\nthrow new FailSubTestException(\"Test failed\");\n}}" },
        { "FailCommand", "fail \"Sub-Test failed\"", "FailCommand{fail \"Sub-Test failed\" => if(true)\n{\nthrow new FailSubTestException(\"Sub-Test failed\");\n}}" },
        { "WarnCommand", "warn", "ERR:GatfSelCodeParseError:Error parsing command at line 3 in file t.sel (warn)" },
        { "WarnCommand", "warn \"Test failed\"", "WarnCommand{warn \"Test failed\" => pushResult(new SeleniumTestResult(get___d___(), this, new WarnSubTestException(\"Test failed\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "WarnCommand", "warn \"Sub-Test failed\"", "WarnCommand{warn \"Sub-Test failed\" => pushResult(new SeleniumTestResult(get___d___(), this, new WarnSubTestException(\"Sub-Test failed\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "PassCommand", "pass", "PassCommand{pass \"\" => pushResult(new SeleniumTestResult(get___d___(), this, new PassSubTestException(\"\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "PassCommand", "pass \"done\"", "PassCommand{pass \"done\" => pushResult(new SeleniumTestResult(get___d___(), this, new PassSubTestException(\"done\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "PassCommand", "pass", "PassCommand{pass \"\" => pushResult(new SeleniumTestResult(get___d___(), this, new PassSubTestException(\"\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "PassCommand", "pass \"Test passed\"", "PassCommand{pass \"Test passed\" => pushResult(new SeleniumTestResult(get___d___(), this, new PassSubTestException(\"Test passed\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" },
        { "PassCommand", "pass \"Sub-Test passed\"", "PassCommand{pass \"Sub-Test passed\" => pushResult(new SeleniumTestResult(get___d___(), this, new PassSubTestException(\"Sub-Test passed\"), getOutDir() + java.io.File.separator + \"<uuid>.png\", ___lp___, null));\n}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
