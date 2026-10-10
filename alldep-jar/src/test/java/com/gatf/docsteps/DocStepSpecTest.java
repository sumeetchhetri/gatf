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
package com.gatf.docsteps;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.Arrays;

import org.junit.jupiter.api.Test;

/** Δ194: the excel / pdf / email step grammar, its parse-time checks and the run-time rebuild. */
class DocStepSpecTest {

    @Test
    void excelReadForms() {
        DocStepSpec s = DocStepSpec.parse("excel", "read \"data/a.xlsx\" sheet Summary cell B3 into amount");
        assertThat(s.verb).isEqualTo("read");
        assertThat(s.file).isEqualTo("data/a.xlsx");
        assertThat(s.get("sheet")).isEqualTo("Summary");
        assertThat(s.get("cell")).isEqualTo("B3");
        assertThat(s.into).isEqualTo("amount");
        assertThat(s.toPairs()).containsExactly("file", "data/a.xlsx", "sheet", "Summary", "cell", "B3");
        assertThat(DocStepSpec.parse("excel", "read a.xlsx range A1:C9 into r").get("range")).isEqualTo("A1:C9");
        DocStepSpec t = DocStepSpec.parse("excel", "read a.xlsx table into rows");
        assertThat(t.get("table")).isEmpty();
        assertThat(t.toCmd()).isEqualTo("excel read \"a.xlsx\" table into rows");
        assertThat(DocStepSpec.parse("excel", "read a.xlsx table B2:D9 into rows").get("table")).isEqualTo("B2:D9");
        assertThat(DocStepSpec.parse("excel", "read a.xlsx into @ctxVar cell $A$1").into).isEqualTo("@ctxVar");
    }

    @Test
    void excelWriteForms() {
        DocStepSpec s = DocStepSpec.parse("excel", "write out/s.xlsx sheet S table A1 from lines");
        assertThat(s.fromVar).isEqualTo("lines");
        assertThat(s.toCmd()).isEqualTo("excel write \"out/s.xlsx\" sheet \"S\" table \"A1\" from lines");
        assertThat(DocStepSpec.parse("excel", "write s.xlsx cell C2 value \"hello world\"").get("value")).isEqualTo("hello world");
        assertThat(DocStepSpec.parse("excel", "write s.xlsx range B2 from grid").fromVar).isEqualTo("grid");
    }

    @Test
    void excelMistakesAreParseErrors() {
        bad("excel", "", "missing verb");
        bad("excel", "\"read\" a.xlsx", "missing verb");
        bad("excel", "shout a.xlsx", "unknown verb");
        bad("excel", "read sheet x cell A1 into v", "missing file path");
        bad("excel", "read a.xlsx cell A1", "missing 'into VAR'");
        bad("excel", "read a.xlsx cell A1 range A1:B2 into v", "exactly one of");
        bad("excel", "read a.xlsx cell 1A into v", "a cell such as B3");
        bad("excel", "read a.xlsx range A1:ZZZZ9 into v", "a cell or range");
        bad("excel", "read a.xlsx cell A1 into \"v\"", "plain variable name");
        bad("excel", "read a.xlsx cell A1 into a-b", "plain variable name");
        bad("excel", "read a.xlsx cell A1 into v into w", "'into' given twice");
        bad("excel", "read a.xlsx cell A1 cell B1 into v", "'cell' given twice");
        bad("excel", "read a.xlsx cell A1 bogus 1 into v", "unknown option 'bogus'");
        bad("excel", "read a.xlsx cell A1 \"stray\" into v", "unexpected value");
        bad("excel", "write a.xlsx cell A1", "needs 'value TEXT'");
        bad("excel", "write a.xlsx cell A1 value 1 into v", "'into' is for excel read");
        bad("excel", "write a.xlsx table A1", "needs 'from VAR'");
        bad("excel", "write a.xlsx table from rows", "needs a start cell");
        bad("excel", "write a.xlsx range A1 value x from rows", "only for a single cell");
        bad("excel", "write a.xlsx table A1 from @ctx", "one plain variable name");
        bad("excel", "read a.xlsx cell A1 from rows into v", "'from' is for excel write");
    }

    @Test
    void variablesDeferChecksToRunTime() {
        // a $variable value is checked only when the step runs
        assertThat(DocStepSpec.parse("excel", "read $file cell $cell into v").get("cell")).isEqualTo("$cell");
        assertThat(DocStepSpec.parse("pdf", "text \"${dir}/a.pdf\" pages \"${p}\" into t").get("pages")).isEqualTo("${p}");
        assertThatThrownBy(() -> DocStepSpec.fromPairs("excel", "read", new String[] {"file", "a.xlsx", "cell", "nope"}, false))
                .hasMessageContaining("a cell such as B3");
    }

    @Test
    void pdfForms() {
        DocStepSpec s = DocStepSpec.parse("pdf", "tables inv.pdf header first skip 1 index 0 into lines");
        assertThat(s.toPairs()).containsExactly("file", "inv.pdf", "header", "first", "skip", "1", "index", "0");
        assertThat(DocStepSpec.parse("pdf", "text inv.pdf pages 2-3 into t").get("pages")).isEqualTo("2-3");
        assertThat(DocStepSpec.parse("pdf", "fields form.pdf into f").into).isEqualTo("f");
        bad("pdf", "tables inv.pdf header top into x", "each, first or none");
        bad("pdf", "tables inv.pdf index -1 into x", "index must be");
        bad("pdf", "text inv.pdf pages 3-2 into t", "1 <= N <= M");
        bad("pdf", "text inv.pdf pages 0 into t", "1 <= N <= M");
        bad("pdf", "text inv.pdf pages one into t", "N or N-M");
        bad("pdf", "fields form.pdf", "missing 'into VAR'");
        bad("pdf", "fields form.pdf sheet x into v", "unknown option 'sheet'");
    }

    @Test
    void emailForms() {
        DocStepSpec s = DocStepSpec.parse("email", "send to a@x.test to b@x.test cc c@x.test from bot@x.test subject \"Hi there\" body hello attach out/a.xlsx attach out/b.pdf server smtp://localhost:2525");
        assertThat(s.all("to")).containsExactly("a@x.test", "b@x.test");
        assertThat(s.all("attach")).containsExactly("out/a.xlsx", "out/b.pdf");
        DocStepSpec r = DocStepSpec.parse("email", "receive server imap://localhost:3143 user ap@x.test password \"${secret:MAIL_PW}\" subject \"Invoice \\d+\" attachment \"\\.xlsx$\" within 5000 delete into mail");
        assertThat(r.has("delete")).isTrue();
        assertThat(r.into).isEqualTo("mail");
        assertThat(r.toCmd()).contains(" delete into mail").contains("password \"${secret:MAIL_PW}\"");
        assertThat(DocStepSpec.parse("email", r.toCmd().substring(6)).toPairs()).isEqualTo(r.toPairs());
        assertThat(DocStepSpec.parse("email", "receive server pop3s://pop.example.test subject x").get("server")).isEqualTo("pop3s://pop.example.test");
    }

    @Test
    void emailMistakesAreParseErrors() {
        bad("email", "send subject x", "at least one 'to ADDR'");
        bad("email", "send to a@x.test", "subject, body or html");
        bad("email", "send to a@x.test body x server imap://h:1", "server must be smtp|smtps");
        bad("email", "send to a@x.test body x server smtp://u:p@h:25", "must not hold credentials");
        bad("email", "send to a@x.test body x into v", "takes no 'into'");
        bad("email", "send to a@x.test body x user bot", "need 'server'");
        bad("email", "send to a@x.test body x password \"${secret:X}\"", "need 'server'");
        bad("email", "receive subject x", "needs 'server imap://");
        bad("email", "receive server smtp://h:25", "server must be imap|imaps|pop3|pop3s");
        bad("email", "receive server imap://h:143/INBOX", "use 'folder'");
        bad("email", "receive server imap://h subject \"(unclosed\"", "not a valid regex");
        bad("email", "receive server imap://h within -1", "within must be");
        bad("email", "receive server imap://h within 99999999999", "within must be");
        bad("email", "receive server imap://h folder \"\"", "empty folder");
    }

    @Test
    void mailPasswordsMustBeSecretRefs() {
        // Δ174: a literal password (or one from a plain variable) never sits in a script
        bad("email", "receive server imap://h user u password hunter2hunter2", "must be a secret reference");
        bad("email", "receive server imap://h user u password \"$pw\"", "must be a secret reference");
        bad("email", "send to a@x.test body x server smtp://h password \"pre${secret:X}\"", "must be a secret reference");
        assertThat(DocStepSpec.parse("email", "send to a@x.test body x server smtp://h user u password \"${secret:vault:kv/mail#pw}\"").get("password"))
                .isEqualTo("${secret:vault:kv/mail#pw}");
        // at run time the value has been resolved already: no second check
        DocStepSpec run = DocStepSpec.fromPairs("email", "receive", new String[] {"server", "imap://h", "password", "resolved-value"}, false);
        assertThat(run.get("password")).isEqualTo("resolved-value");
    }

    @Test
    void parseTimeChecksUseTheRunTimeValue() {
        // the escaping hook maps the raw value first (WsCommand.runTimeValue in the real parser)
        assertThatThrownBy(() -> DocStepSpec.parse("excel", "read a.xlsx cell X into v", v -> v.replace("X", "B9!"))).hasMessageContaining("B9!");
        assertThat(DocStepSpec.parse("excel", "read a.xlsx cell X into v", v -> v.replace("X", "B9")).get("cell")).isEqualTo("X");
    }

    @Test
    void fromPairsRejectsUnknownKeysAndOddArrays() {
        assertThatThrownBy(() -> DocStepSpec.fromPairs("pdf", "text", new String[] {"file"}, false)).hasMessageContaining("bad arguments");
        assertThatThrownBy(() -> DocStepSpec.fromPairs("pdf", "text", new String[] {"file", "a.pdf", "into", "x"}, false)).hasMessageContaining("unknown argument into");
        assertThatThrownBy(() -> DocStepSpec.fromPairs("pdf", "text", new String[] {}, false)).hasMessageContaining("missing file path");
        assertThatThrownBy(() -> DocStepSpec.fromPairs("pdf", "zip", new String[] {}, false)).hasMessageContaining("unknown verb");
        assertThat(DocStepSpec.verbs("excel")).isEqualTo(Arrays.asList("read", "write"));
    }

    private static void bad(String kind, String args, String msg) {
        assertThatThrownBy(() -> DocStepSpec.parse(kind, args)).as(kind + " " + args).isInstanceOf(IllegalArgumentException.class).hasMessageContaining(msg);
    }
}
