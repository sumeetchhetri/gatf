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
 * Δ182 pin, blocks + structure family (BreakCommand, ContinueCommand, EndCodeCommand, EndCommand, EndValueListCommand, ImportCommand, IncludeCommand, JavaControlCommand, RequireCommand, StartCommand, ValueListCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182StructurePinTest {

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
        { "StartCommand", "{", "StartCommand{{ => \n{\n}" },
        { "EndCommand", "}", "EndCommand{} => \n}\n}" },
        { "EndValueListCommand", "]", "EndValueListCommand{] => }" },
        { "EndCodeCommand", ">>>", "EndCodeCommand{null => }" },
        { "EndCodeCommand", "end code", "EndCodeCommand{null => }" },
        { "BreakCommand", "break", "ERR:GatfSelCodeParseError:Error parsing command at line 3 in file t.sel (break)" },
        { "ContinueCommand", "continue", "ERR:GatfSelCodeParseError:Error parsing command at line 3 in file t.sel (continue)" },
        { "JavaControlCommand", "#jif(1==1) {} else {}", "JavaControlCommand{#jif(1==1) {} else {} => if(1==1) {} else {}}" },
        { "JavaControlCommand", "#jfor(int i=0;i<10;i++){}", "JavaControlCommand{#jfor(int i=0;i<10;i++){} => for(int i=0;i<10;i++){}}" },
        { "RequireCommand", "require java.util.Date", "RequireCommand{require java.util.Date => import java.util.Date;\n}" },
        { "RequireCommand", "require [java.util.List, java.math.BigDecimal]", "RequireCommand{require [java.util.List, java.math.BigDecimal] => import [java.util.List;\nimport java.math.BigDecimal];\n}" },
        { "IncludeCommand", "include a/b/c/t1.sel", "IncludeCommand{include a/b/c/t1.sel => }" },
        { "IncludeCommand", "include t2.sel", "IncludeCommand{include t2.sel => }" },
        { "ImportCommand", "import a/b/c/t1.sel", "ImportCommand{import a/b/c/t1.sel => }" },
        { "ImportCommand", "import t2.sel", "ImportCommand{import t2.sel => }" },
        { "ValueListCommand", "['abc', 'sss']", "ValueListCommand{[\n] => }" },
        { "ValueListCommand", "[123, 234]", "ValueListCommand{[\n] => }" },
        { "ValueListCommand", "[true, false]", "ValueListCommand{[\n] => }" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
