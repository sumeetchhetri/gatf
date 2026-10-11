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
 * Δ182 pin, mobile gestures family (MHideKeyPadCommand, MPinchCommand, MRotateCommand, MShakeCommand, MSwipeCommand, MZoomCommand): each line's parse result (class tree, toCmd() and javacode()), or its
 * parse error, exactly as the nested Command classes produced it before the move. Generated from a probe of the
 * base build and first run green against the base; UUIDs and nanoTime screenshot names are normalised.
 */
class Delta182MobilePinTest {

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
        { "MZoomCommand", "zoom 123 234", "MZoomCommand{ => \nmzoompinch(___cw___, null, 123, 234, true);}" },
        { "MZoomCommand", "zoom id@'ele'", "MZoomCommand{ => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'ele' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'ele' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\nmzoompinch(___cw___, ___ce___.get(0), -1, -1, true);}" },
        { "MPinchCommand", "pinch 123 234", "MPinchCommand{ => \nmzoompinch(___cw___, null, 123, 234, false);}" },
        { "MPinchCommand", "pinch id@'ele'", "MPinchCommand{ => ___ce___ = handleWaitFuncWL(___cw___, null, ___ce___, 60, \"\", new String[] {evaluate(\"ele\"), evaluate(\"\")}, new String[]{\"id\", \"\"}, null, false, null, new String[]{}, null, null, null, \"Element not found by selector id@'ele' at line number 3 \", false, 1000, false, \"t.sel\", 3 ,\"\");\n\nGatfAssert.assertTrue(\"Element not found by selector id@'ele' at line number 3 \", ___ce___!=null && !___ce___.isEmpty());\nmzoompinch(___cw___, ___ce___.get(0), -1, -1, false);}" },
        { "MSwipeCommand", "swipe 123 234 200 300", "MSwipeCommand{ => \ndoSwipe(___cw___, new org.openqa.selenium.Point(123, 234), new org.openqa.selenium.Point(200, 300), 1000);}" },
        { "MRotateCommand", "rotate", "MRotateCommand{ => mobileRotate(___cw___);}" },
        { "MHideKeyPadCommand", "hidekeypad", "MHideKeyPadCommand{ => mobileHideKeypad(___cw___);}" },
        { "MShakeCommand", "shake", "MShakeCommand{ => mobileShake(___cw___);}" }
    };

    @Test
    void everyLineParsesAndEmitsAsBefore() {
        for (String[] r : ROWS) assertThat(run(r[1])).as(r[0] + ": " + r[1]).isEqualTo(r[2]);
    }
}
