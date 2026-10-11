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
 * Δ182 pin, data + variables family (ConfigPropsCommand, DSQueryCommand, DynPropsCommand, FileVarCommand, JsVarCommand, NlpExecSubTestCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182DataVarsPinTest {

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
        { "JsVarCommand", "jsvar var1 'return \"123\"'", "JsVarCommand{jsvar var1 \"return \"123\"\" => Object var1 = null;\nif (___ocw___ instanceof JavascriptExecutor) {\nvar1 = ((JavascriptExecutor)___ocw___).executeScript(evaluate(\"return \\\"123\\\"\"));\n}}" },
        { "JsVarCommand", "jsvar var1 'return $(\"#elid\").val()'", "JsVarCommand{jsvar var1 \"return $(\"#elid\").val()\" => Object var1 = null;\nif (___ocw___ instanceof JavascriptExecutor) {\nvar1 = ((JavascriptExecutor)___ocw___).executeScript(evaluate(\"return $(\\\"#elid\\\").val()\"));\n}}" },
        { "FileVarCommand", "filevar v1,@v2,@v3 \"(.*)|(.*),(.*)\" \"$1,ABC_$2,BCD$3EFG\"", "FileVarCommand{filevar v1,@v2,@v3 regex $1,ABC_$2,BCD$3EFG => if(get__loopcontext__var(\"ft\").equals(\"t\") && !get__loopcontext__var(\"n\").equals(\"n\")) setupFileVar(\"(.*)|(.*),(.*)\", new String[]{evaluate(\"v1\"),evaluate(\"@v2\"),evaluate(\"@v3\")}, new String[]{\"$1\",\"ABC_$2\",\"BCD$3EFG\"});\n}" },
        { "FileVarCommand", "filevar v1 \"([a-z]+)\" \"$1\"", "FileVarCommand{filevar v1 regex $1 => if(get__loopcontext__var(\"ft\").equals(\"t\") && !get__loopcontext__var(\"n\").equals(\"n\")) setupFileVar(\"([a-z]+)\", new String[]{evaluate(\"v1\")}, new String[]{\"$1\"});\n}" },
        { "DSQueryCommand", "ds query sqldb \"select 1\"", "DSQueryCommand{dsq sqldb select 1 => executeQuery(\"sqldb\", evaluate(\"select 1\"));\n}" },
        { "DSQueryCommand", "#dsq sqldb \"update some_table set cola = 'value' where colb = 1\"", "ERR:GatfSelCodeParseError:Error at line 3 in file t.sel (#dsq sqldb \"update some_table set cola = 'value' where colb = 1\")" },
        { "ConfigPropsCommand", "config a/b/c/t1.props", "ERR:NullPointerException" },
        { "ConfigPropsCommand", "config t2.props", "ERR:NullPointerException" },
        { "DynPropsCommand", "dynprops a/b/c/t1.props", "DynPropsCommand{dynprops a/b/c/t1.props => }" },
        { "DynPropsCommand", "dynprops t2.props", "DynPropsCommand{dynprops t2.props => }" },
        { "NlpExecSubTestCommand", "@call \"func1\" @1 (arg1:1 arg2:abc)", "ERR:GatfSelCodeParseError:Error at line 3 in file t.sel (@call \"func1\" @1 (arg1:1 arg2:abc))" },
        { "NlpExecSubTestCommand", "{", "StartCommand{{ => \n{\n}" },
        { "NlpExecSubTestCommand", "select index@$v{arg1} id@\"$v{arg2}\"", "WaitTillElementVisibleOrInvisibleCommand{??- id@'$v{arg2}' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"$v{arg2}\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, evaluate(\"index\"), false, evaluate(\"$v{arg1}\"), new String[]{}, \"select\", null, null, \"Element not found by selector id@'$v{arg2}' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[SelectCommand{select \"index\" => \nSelect ___w___1 = new Select(___w___0.get(0));\n___w___1.selectByIndex(Integer.parseInt(evaluate(\"$v{arg1}\")));};]" },
        { "NlpExecSubTestCommand", "}", "EndCommand{} => \n}\n}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
