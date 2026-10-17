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

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;

import org.junit.jupiter.api.Test;

/**
 * Δ182 (Command.java extraction), family 1: navigation + waits (goto, back, forward, refresh, waitready, sleep),
 * moved out of Command.java into top-level classes behind the same dispatch. The other families are pinned by
 * Delta182*PinTest; this class also checks the whole promotion (MOVED) and what stays nested (LEFT_NESTED). Pins the parse result and the
 * emitted Java of each keyword (values taken from the pre-move nested classes), so the move is provably a no-op
 * also for keywords the codegen corpus does not cover (waitready, odd goto/sleep arguments).
 */
class Delta182NavWaitExtractionTest {

    private static Command parseLine(String line) {
        Command.CommandState st = new Command.CommandState();
        return Command.parse(new Object[] { line, 3, new java.io.File("t.sel"), "", st, "t.sel" }, st, null);
    }

    private static void same(String line, Class<?> cls, String toCmd, String javacode) {
        Command c = parseLine(line);
        assertThat(c).as(line).isNotNull();
        assertThat(c.getClass().getSimpleName()).as(line).isEqualTo(cls.getSimpleName());
        assertThat(c.toCmd()).as(line).isEqualTo(toCmd);
        assertThat(c.javacode()).as(line).isEqualTo(javacode);
    }

    @Test
    void navigationKeywordsParseAndEmitAsBefore() {
        same("back", BackCommand.class, "back", "___cw___.navigate().back();");
        same("BACK", BackCommand.class, "back", "___cw___.navigate().back();");
        same("forward", ForwardCommand.class, "forward", "___cw___.navigate().forward();");
        same("refresh", RefreshCommand.class, "refresh", "refresh(___cw___);\n");
        same("goto http://a.test/x?q=1", GotoCommand.class, "goto http://a.test/x?q=1",
                "navigateTo(___cw___, evaluate(\"http://a.test/x?q=1\"));\n");
        same("goto \"http://a.test/p q\"", GotoCommand.class, "goto http://a.test/p q",
                "navigateTo(___cw___, evaluate(\"http://a.test/p q\"));\n");
        same("goto ${base}/c:\\d", GotoCommand.class, "goto ${base}/c:\\d",
                "navigateTo(___cw___, evaluate(\"${base}/c:\\\\d\"));\n");
        assertThat(((GotoCommand) parseLine("goto   http://a.test  ")).url()).isEqualTo("http://a.test");
    }

    @Test
    void waitKeywordsParseAndEmitAsBefore() {
        same("waitready", WaitForReady.class, "waitready", "waitForReady(___cw___);\n");
        same("sleep 250", SleepCommand.class, "sleep 250", "sleep(250);\n");
        same("sleep   1000  ", SleepCommand.class, "sleep 1000", "sleep(1000);\n");
        same("sleep soon", SleepCommand.class, "sleep 0", "sleep(0);\n");   // unparsable stays a silent 0, as before
    }

    /** Every class Δ182 promoted out of Command.java (navigation + waits, then nine more families; see DELTA-182). */
    static final String[] MOVED = {
            "AlertCommand",
            "BackCommand",
            "BreakCommand",
            "BrowserCommand",
            "CanvasCommand",
            "CapabilitySetPropertyCommand",
            "ClearCommand",
            "ClickCommand",
            "CloseCommand",
            "ConfigPropsCommand",
            "ConfirmCommand",
            "ContinueCommand",
            "DSQueryCommand",
            "DriverCommand",
            "DynPropsCommand",
            "EleScreenshotCommand",
            "EndCodeCommand",
            "EndCommand",
            "EndValueListCommand",
            "ExecJsCommand",
            "ExecJsFileCommand",
            "FailCommand",
            "FileVarCommand",
            "ForwardCommand",
            "GotoCommand",
            "HoverCommand",
            "HttpCommand",
            "ImportCommand",
            "IncludeCommand",
            "JavaControlCommand",
            "JsVarCommand",
            "LayerCommand",
            "MHideKeyPadCommand",
            "MPinchCommand",
            "MRotateCommand",
            "MShakeCommand",
            "MSwipeCommand",
            "MZoomCommand",
            "MailCommand",
            "MaximizeCommand",
            "ModeCommand",
            "NetworkAPIInterceptCommand",
            "NlpExecSubTestCommand",
            "NoopCommand",
            "PassCommand",
            "PrintPDFCommand",
            "ReadImageTextCommand",
            "ReadQRCodeBarCodeCommand",
            "RefreshCommand",
            "RequireCommand",
            "SaveImageCommand",
            "ScreenshotCommand",
            "ScrollCommand",
            "SettingCommand",
            "SleepCommand",
            "StartCommand",
            "SubmitCommand",
            "UploadCommand",
            "ValueListCommand",
            "WaitForReady",
            "WarnCommand" };

    /** Left nested on purpose: moving them needs a non-verbatim edit elsewhere (Δ207 takes them; see DELTA-182). */
    static final String[] LEFT_NESTED = { "CommandState", "GatfSelCodeParseError", "CommentCommand", "MultiCommentCommand",
            "EndMultiCommentCommand", "ValueCommand", "FindCommandImpl", "ElseIfCommand", "ElseCommand", "ProviderLoopCommand",
            "FrameCommand", "HoverAndClickCommand", "DoubleClickCommand" };

    @Test
    void theMovedClassesAreTopLevelAndNoLongerNestedInCommand() throws Exception {
        for (String n : MOVED) {
            Class<?> c = Class.forName("com.gatf.selenium." + n);
            assertThat(c.getEnclosingClass()).as(n).isNull();
            assertThat(Command.class.isAssignableFrom(c)).as(n).isTrue();
            assertThat(Modifier.isPublic(c.getModifiers())).as(n).isTrue();
            // the docs/help reflection (SeleasyDocsDriftTest, Command.main) still finds each sample
            Method m = c.getMethod("toSampleSelCmd");
            assertThat(Modifier.isStatic(m.getModifiers())).as(n).isTrue();
        }
        assertThat(Arrays.stream(Command.class.getDeclaredClasses()).map(Class::getSimpleName)).containsExactlyInAnyOrder(LEFT_NESTED);
    }
}
