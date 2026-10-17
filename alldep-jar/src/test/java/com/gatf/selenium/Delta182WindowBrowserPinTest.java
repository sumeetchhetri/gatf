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
 * Δ182 pin, window + browser family (BrowserCommand, CloseCommand, LayerCommand, MaximizeCommand, ModeCommand, SettingCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182WindowBrowserPinTest {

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
        { "CloseCommand", "close", "CloseCommand{close => ___cw___.close();}" },
        { "CloseCommand", "close 1", "CloseCommand{close 1 => List<String> ___w___1 = new java.util.ArrayList<String> (__handles__(___ocw___));\nif(___w___1!=null && 1>=0 && ___w___1.size()>1)\n{\n___ocw___.switchTo().window(___w___1.get(1)).close();\n}}" },
        { "CloseCommand", "close others", "CloseCommand{close others => List<String> ___w___1 = new java.util.ArrayList<String> (__handles__(___ocw___));\nfor(int ___vd___1=1;___vd___1<___w___1.size();___vd___1++)\n{\n___ocw___.switchTo().window(___w___1.get(___vd___1)).close();\n}}" },
        { "MaximizeCommand", "maximize", "MaximizeCommand{maximize => ___cw___.manage().window().maximize();}" },
        { "BrowserCommand", "open chrome", "ERR:NullPointerException" },
        { "BrowserCommand", "open firefox \"my-ff-sess\"", "ERR:NullPointerException" },
        { "LayerCommand", "layer id@\"loader-icon\"", "LayerCommand{layer id@######<uuid>###### => }" },
        { "LayerCommand", "layer id@\"overlay-div\"", "LayerCommand{layer id@######<uuid>###### => }" },
        { "ModeCommand", "mode normal", "ERR:NullPointerException" },
        { "ModeCommand", "mode integration", "ERR:NullPointerException" },
        { "SettingCommand", "setting width 100", "SettingCommand{setting width 100 => Dimension ___w___1 = ___cw___.manage().window().getSize();\n___cw___.manage().window().setSize(new Dimension(100, ___w___1.getHeight()));}" },
        { "SettingCommand", "setting height 100", "SettingCommand{setting height 100 => Dimension ___w___1 = ___cw___.manage().window().getSize();\n___cw___.manage().window().setSize(new Dimension(___w___1.getWidth(), 100));}" },
        { "SettingCommand", "setting posx 100", "SettingCommand{setting posx 100 => Point ___w___1 = ___cw___.manage().window().getPosition();\n___cw___.manage().window().setPosition(new Point(100, ___w___1.getY()));}" },
        { "SettingCommand", "setting posy 100", "SettingCommand{setting posy 100 => Point ___w___1 = ___cw___.manage().window().getPosition();\n___cw___.manage().window().setPosition(new Point(___w___1.getX(), 100));}" },
        { "SettingCommand", "setting clk_focus true", "SettingCommand{setting clk_focus true => addSettingVal(___cw___, \"clk_focus\", \"true\");}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
