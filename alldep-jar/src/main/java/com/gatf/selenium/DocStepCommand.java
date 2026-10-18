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

import com.gatf.docsteps.DocStepSpec;

/**
 * Δ194: {@code excel …}, {@code pdf …} and {@code email …}: document steps (Excel cells / ranges / tables, PDF text /
 * tables / form fields, email send and receive-and-check). See {@link DocStepSpec} for the grammar and
 * {@link com.gatf.docsteps.DocSteps} for the run time.
 */
public class DocStepCommand extends Command {

    final DocStepSpec spec;

    DocStepCommand(String kind, String val, Object[] cmdDetails, CommandState state) {
        super(cmdDetails, state);
        DocStepSpec s = null;
        try {
            s = DocStepSpec.parse(kind, val, WsCommand::runTimeValue);
        } catch (IllegalArgumentException e) {
            throwParseError(cmdDetails, e);
        }
        spec = s;
    }

    String toCmd() {
        return spec.toCmd();
    }

    String javacode() {
        return javacode(spec);
    }

    /**
     * {@code { Outcome o = DocSteps.run(projectDir, kind, verb, new String[]{key, evaluate(value), …}, input);
     * __traceAction__(kind, o.detail); ___add_var__(into, o.value); }}. Values go through {@code esc()} and
     * {@code evaluate()}; variable names were checked to be plain identifiers when the step was parsed.
     */
    static String javacode(DocStepSpec spec) {
        StringBuilder b = new StringBuilder("{\ncom.gatf.docsteps.DocSteps.Outcome __docstep__ = com.gatf.docsteps.DocSteps.run(")
                .append("com.gatf.docsteps.DocSteps.projectDir(get___cxt___()), \"").append(spec.kind).append("\", \"")
                .append(spec.verb).append("\", new String[]{");
        java.util.List<String> p = spec.toPairs();
        for (int i = 0; i < p.size(); i += 2) {
            if (i > 0) b.append(", ");
            b.append('"').append(p.get(i)).append("\", evaluate(\"").append(esc(p.get(i + 1))).append("\")");
        }
        b.append("}, ").append(spec.fromVar == null ? "null" : "___get_var__(\"" + spec.fromVar + "\")").append(");\n");
        b.append("__traceAction__(\"").append(spec.kind).append("\", __docstep__.detail);\n");
        if (spec.into != null) {
            if (spec.into.startsWith("@")) b.append("___cxt___add_param__(\"").append(spec.into.substring(1)).append("\", __docstep__.value);\n");
            else b.append("___add_var__(\"").append(spec.into).append("\", __docstep__.value);\n");
        }
        return b.append("}\n").toString();
    }

    public static String[] toSampleSelCmd() {
        return new String[] {
            "Document steps: read and write Excel cells, ranges and tables; read PDF text, tables and form fields; send an email and wait for one that matches",
            "\texcel read {file} [sheet {name}] cell {A1}|range {A1:C9}|table [{A1:D20}] into {var}",
            "\texcel write {file} [sheet {name}] cell {A1} value {text}|range {A1} from {var}|table {A1} from {var}",
            "\tpdf text {file} [pages {N|N-M}] into {var}",
            "\tpdf tables {file} [header each|first|none] [skip {pages}] [index {N}] into {var}",
            "\tpdf fields {file} into {var}",
            "\temail send to {address}... [cc {address}]... [from {address}] [subject {text}] [body {text}] [html {html}] [attach {file}]... [server smtp|smtps://{host}:{port}] [user {name}] [password ${secret:{ref}}]",
            "\temail receive server imap|imaps|pop3|pop3s://{host}:{port} [user {name}] [password ${secret:{ref}}] [folder {name}] [from {regex}] [to {regex}] [subject {regex}] [body {regex}] [attachment {regex}] [attachfile {file}] [within {ms}] [saveto {folder}] [delete] [into {var}]",
            "Examples :-",
            "\tpdf tables \"fixtures/invoice-42.pdf\" index 0 into lines",
            "\tpdf text \"fixtures/invoice-42.pdf\" pages 1 into invoiceText",
            "\tpdf fields \"fixtures/claim-form.pdf\" into claim",
            "\texcel write \"out/summary.xlsx\" sheet Summary table A1 from lines",
            "\texcel write \"out/summary.xlsx\" sheet Summary cell F1 value \"checked\"",
            "\texcel read \"out/summary.xlsx\" sheet Summary cell B2 into firstAmount",
            "\texcel read \"data/prices.xlsx\" table into prices",
            "\temail send to \"ap@example.test\" from \"bot@example.test\" subject \"Invoice 42 summary\" body \"See attached.\" attach \"out/summary.xlsx\" server \"smtp://localhost:3025\"",
            "\temail receive server \"imap://localhost:3143\" user \"ap@example.test\" password \"${secret:MAIL_PASSWORD}\" subject \"Invoice 42\" attachfile \"out/summary.xlsx\" within 10000 into mail",
        };
    }
    /** Δ207: parse factory for `excel` (Δ194) (moved from the Command.parse dispatch). */
    static Command parseExcel(String cmd, Object[] cmdDetails, CommandState state) {
        return new DocStepCommand("excel", state.unsanitize(cmd.substring(6).trim()), cmdDetails, state);
    }
    /** Δ207: parse factory for `pdf` (Δ194) (moved from the Command.parse dispatch). */
    static Command parsePdf(String cmd, Object[] cmdDetails, CommandState state) {
        return new DocStepCommand("pdf", state.unsanitize(cmd.substring(4).trim()), cmdDetails, state);
    }
    /** Δ207: parse factory for `email` (Δ194) (moved from the Command.parse dispatch). */
    static Command parseEmail(String cmd, Object[] cmdDetails, CommandState state) {
        return new DocStepCommand("email", state.unsanitize(cmd.substring(6).trim()), cmdDetails, state);
    }
}
