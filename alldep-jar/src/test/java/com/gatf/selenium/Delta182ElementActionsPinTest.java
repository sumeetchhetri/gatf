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
 * Δ182 pin, element actions family (CanvasCommand, ClearCommand, ClickCommand, HoverCommand, ScrollCommand, SubmitCommand, UploadCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182ElementActionsPinTest {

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
        { "ClickCommand", "click id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"click\", null, null, \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[ClickCommand{click => \nclickAction(___ocw___, ___w___0, \"null\");\n};]" },
        { "ClickCommand", "clickfo id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"clickfo\", null, null, \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[ClickCommand{clickfo => \nclickAction(___ocw___, ___w___0, \"fo\");\n};]" },
        { "ClickCommand", "clicknf id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"clicknf\", null, null, \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[ClickCommand{clicknf => \nclickAction(___ocw___, ___w___0, \"nf\");\n};]" },
        { "ClearCommand", "clear id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"clear\", null, null, \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[ClearCommand{clear => \n___w___0.get(0).clear();};]" },
        { "ScrollCommand", "scroll up", "ScrollCommand{scroll up => if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"window.scrollBy(0,-20)\");\n}" },
        { "ScrollCommand", "scroll id@dsdsd", "ScrollCommand{scroll id@dsdsd => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"dsdsd\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'dsdsd' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'dsdsd' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());if (___ocw___ instanceof JavascriptExecutor) ((JavascriptExecutor)___ocw___).executeScript(\"arguments[0].scrollIntoView(true)\", ___ce___.get(0));\nsleep(1000);\n}" },
        { "SubmitCommand", "submit id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"submit\", null, null, \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[SubmitCommand{submit => \n___w___0.get(0).submit();};]" },
        { "HoverCommand", "hover", "WaitTillElementVisibleOrInvisibleCommand{??- hover => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {\"\", \"\"}, new String[]{\"hover\", \"\"}, evaluate(\"hover\"), true, null, new String[]{}, null, null, null, \"Element not found by selector hover at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}" },
        { "HoverCommand", "hover xpath@\"//a\"", "ERR:NullPointerException" },
        { "HoverCommand", "hover id@'abc'", "ERR:NullPointerException" },
        { "UploadCommand", "upload '/path/to/file.txt' id@'ele1'", "WaitTillElementVisibleOrInvisibleCommand{??- id@'ele1' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele1\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, \"upload\", null, evaluate(\"/path/to/file.txt\"), \"Element not found by selector id@'ele1' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n}[UploadCommand{upload \"/path/to/file.txt\" => \nuploadFile(___ocw___, ___w___0, evaluate(\"/path/to/file.txt\"), 1);};]" },
        { "CanvasCommand", "canvas xpath@\"asds\"", "CanvasCommand{canvas  xpath@'asds' => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"asds\"), evaluate(\"\")}, new String[]{\"xpath\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector xpath@'asds' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector xpath@'asds' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());if (___ocw___ instanceof JavascriptExecutor) {((JavascriptExecutor)___ocw___).executeScript(\"var c = arguments[0];var ctx = c.getContext(\\\"2d\\\");ctx.beginPath();ctx.arc(30, 30, 10, 0, 2 * Math.PI);ctx.stroke();\", ___ce___.get(0));}}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
