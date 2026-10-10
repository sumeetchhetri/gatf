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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.File;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.gatf.docsteps.DocSteps;
import com.gatf.docsteps.DocStepSpec;
import com.gatf.docsteps.ExcelSteps;
import com.gatf.docsteps.MailSteps;
import com.gatf.docsteps.TestDocs;
import com.gatf.secret.Redactor;
import com.gatf.secret.Secrets;
import com.gatf.simulators.EmailGateway;

/**
 * Δ194: the excel / pdf / email seleasy steps parse to {@link DocStepCommand}, emit one {@code DocSteps.run} call
 * with every value evaluated, and report errors at parse time. The acceptance script (an invoice PDF table into an
 * Excel summary, mailed and asserted as received with that attachment) runs against fixture SMTP / IMAP servers.
 */
class DocStepCommandTest {

    private static Command parse(String line) {
        Command.CommandState st = new Command.CommandState();
        return Command.parse(new Object[] { line, 1, new File("t.sel"), "", st, "t.sel" }, st, null);
    }

    @Test
    void stepsParseToDocStepCommandAndEmitOneRunCall() {
        Command c = parse("excel read \"data/prices.xlsx\" sheet Prices cell B3 into price");
        assertThat(c).isInstanceOf(DocStepCommand.class);
        assertThat(c.javacode()).isEqualTo("{\ncom.gatf.docsteps.DocSteps.Outcome __docstep__ = com.gatf.docsteps.DocSteps.run("
                + "com.gatf.docsteps.DocSteps.projectDir(get___cxt___()), \"excel\", \"read\", new String[]{"
                + "\"file\", evaluate(\"data/prices.xlsx\"), \"sheet\", evaluate(\"Prices\"), \"cell\", evaluate(\"B3\")}, null);\n"
                + "__traceAction__(\"excel\", __docstep__.detail);\n"
                + "___add_var__(\"price\", __docstep__.value);\n}\n");
        assertThat(c.toCmd()).isEqualTo("excel read \"data/prices.xlsx\" sheet \"Prices\" cell \"B3\" into price");
        assertThat(parse("excel write out.xlsx table A1 from lines").javacode()).contains("}, ___get_var__(\"lines\"));\n").doesNotContain("___add_var__");
        assertThat(parse("pdf fields form.pdf into @claim").javacode()).contains("___cxt___add_param__(\"claim\", __docstep__.value);");
        assertThat(parse("email send to a@x.test body hi").javacode()).contains("\"email\", \"send\", new String[]{\"to\", evaluate(\"a@x.test\"), \"body\", evaluate(\"hi\")}, null);")
                .doesNotContain("___add_var__");
        assertThat(parse("EXCEL read a.xlsx cell A1 into v")).isInstanceOf(DocStepCommand.class);
        assertThat(parse("Pdf text a.pdf into v")).isInstanceOf(DocStepCommand.class);
    }

    @Test
    void valuesCannotBreakOutOfTheJavaString() {
        String js = parse("email send to a@x.test body \"x\\\"); System.exit(1); //\"").javacode();
        assertThat(js).contains("\"body\", evaluate(\"x\\\"); System.exit(1); //\")}");
        js = parse("email receive server imap://h subject \"Invoice \\d+ \\\"paid\\\"\" into m").javacode();
        assertThat(js).contains("\"subject\", evaluate(\"Invoice \\\\d+ \\\"paid\\\"\")");
        js = parse("excel read 'C:\\data\\a.xlsx' cell A1 into v").javacode();
        assertThat(js).contains("evaluate(\"C:\\\\data\\\\a.xlsx\")");
    }

    @Test
    void mistakesAreParseErrors() {
        assertThatThrownBy(() -> parse("excel shout a.xlsx")).hasStackTraceContaining("unknown verb");
        assertThatThrownBy(() -> parse("excel read a.xlsx cell A1")).hasStackTraceContaining("missing 'into VAR'");
        assertThatThrownBy(() -> parse("pdf tables a.pdf header top into x")).hasStackTraceContaining("each, first or none");
        assertThatThrownBy(() -> parse("email receive server imap://h password hunter22")).hasStackTraceContaining("must be a secret reference");
        assertThatThrownBy(() -> parse("email receive server imap://h subject \"(x\"")).hasStackTraceContaining("not a valid regex");
        assertThatThrownBy(() -> parse("excel read a.xlsx cell A1 into \"x\\\"); hack(\"")).hasStackTraceContaining("plain variable name");
    }

    @Test
    void wordsStartingWithTheseKeywordsAreNotTheseSteps() {
        for (String line : new String[] {"excelx a", "pdfx a", "emailer a", "printpdf 'x.pdf'"}) {
            Throwable t = org.assertj.core.api.Assertions.catchThrowable(() -> parse(line));
            if (t == null) {
                assertThat(parse(line)).isNotInstanceOf(DocStepCommand.class);
            } else {
                assertThat(org.apache.commons.lang3.exception.ExceptionUtils.getStackTrace(t)).doesNotContain("DocStepSpec");
            }
        }
    }

    /** The acceptance script, as in the corpus and the how-to page. */
    static final String[] SCRIPT = {
        "pdf tables \"fixtures/invoice-42.pdf\" index 0 into lines",
        "excel write \"out/summary.xlsx\" sheet Summary table A1 from lines",
        "excel write \"out/summary.xlsx\" sheet Summary cell E1 value \"checked\"",
        "email send to \"ap@example.test\" from \"bot@example.test\" subject \"Invoice 42 summary\" body \"See attached.\" attach \"out/summary.xlsx\" server \"smtp://127.0.0.1:SMTP\"",
        "email receive server \"imap://127.0.0.1:IMAP\" user \"ap@example.test\" password \"${secret:file:secrets/mail-password.txt}\" subject \"Invoice 42\" attachfile \"out/summary.xlsx\" within 10000 into mail",
    };

    @Test
    @SuppressWarnings("unchecked")
    void acceptanceInvoicePdfToExcelToMail(@TempDir Path project) throws Exception {
        String password = "Accept-194-Mail-Pw";
        Files.createDirectories(project.resolve("secrets"));
        Files.writeString(project.resolve("secrets/mail-password.txt"), password + "\n");
        TestDocs.invoicePdf(project.resolve("fixtures/invoice-42.pdf"));
        int smtp = TestDocs.freePort(), imap = TestDocs.freePort();
        EmailGateway gw = new EmailGateway();
        gw.start(new Object[] {"ap@example.test", password, false, smtp, imap});
        Secrets.configure(project);
        Map<String, Object> vars = new HashMap<String, Object>();
        List<String> trace = new ArrayList<String>();
        try {
            for (String line : SCRIPT) {
                Command c = parse(line.replace("SMTP", String.valueOf(smtp)).replace("IMAP", String.valueOf(imap)));
                assertThat(c).as(line).isInstanceOf(DocStepCommand.class);
                DocStepSpec s = ((DocStepCommand) c).spec;
                // what the generated code does: esc() + evaluate() each value (secret refs resolve here), then run
                List<String> p = s.toPairs();
                String[] kv = new String[p.size()];
                for (int i = 0; i < p.size(); i += 2) {
                    kv[i] = p.get(i);
                    kv[i + 1] = Secrets.expand(WsCommand.runTimeValue(p.get(i + 1)));
                }
                DocSteps.Outcome o = DocSteps.run(project.toFile(), s.kind, s.verb, kv, s.fromVar == null ? null : vars.get(s.fromVar));
                trace.add(s.kind + ": " + o.detail);
                if (s.into != null) vars.put(s.into, o.value);
            }
        } finally {
            gw.stop();
        }
        List<Map<String, String>> lines = (List<Map<String, String>>) vars.get("lines");
        assertThat(lines).extracting(m -> m.get("Item")).containsExactly("Widget", "Gadget", "Service fee");
        Path xlsx = project.resolve("out/summary.xlsx");
        assertThat(ExcelSteps.readTable(xlsx, "Summary", "A1:C4")).extracting(m -> m.get("Amount")).containsExactly("40", "75.5", "5");
        assertThat(ExcelSteps.readCell(xlsx, "Summary", "E1")).isEqualTo("checked");
        Map<String, Object> mail = (Map<String, Object>) vars.get("mail");
        assertThat(mail.get("subject")).isEqualTo("Invoice 42 summary");
        List<Map<String, Object>> att = (List<Map<String, Object>>) mail.get("attachments");
        assertThat(att).singleElement().satisfies(a -> {
            assertThat(a.get("name")).isEqualTo("summary.xlsx");
            try {
                assertThat(a.get("sha256")).isEqualTo(MailSteps.sha256(xlsx));
            } catch (java.io.IOException e) {
                throw new AssertionError(e);
            }
        });
        // the resolved password is masked everywhere it could surface
        assertThat(Redactor.mask("pw=" + password)).isEqualTo("pw=" + Redactor.MASK);
        assertThat(String.join("\n", trace)).doesNotContain(password).contains("email: received 'Invoice 42 summary'");
        assertThat(mail.toString()).doesNotContain(password);
    }
}
